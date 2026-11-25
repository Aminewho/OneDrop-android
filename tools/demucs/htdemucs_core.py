"""
The part of htdemucs that runs in ONNX Runtime on the phone.

htdemucs (demucs 4.1.0, `demucs/htdemucs.py`, `HTDemucs.forward`) starts with an
STFT and ends with an inverse STFT, on complex numbers, which ONNX can't export.
`HTDemucsCore` is the same forward pass without them: it takes the segment and
its spectrogram (computed outside, see `reference.py`), and returns the two
branches' outputs, denormalized, before the masking and the inverse STFT.

Everything between is the original code, in the same order, using the model's
own layers and weights.
"""

import math

import torch
import torch.nn.functional as F
from einops import rearrange
from torch import nn


class ChunkedAttention(nn.Module):
    """
    nn.MultiheadAttention (batch first, no mask, eval) computed a block of
    queries at a time: the same result, but the score table of one block is
    alive at once instead of the whole one. In htdemucs' cross-transformer a
    whole table is 8 heads x 2688 x 2688 floats, 220 MB, with 2 or 3 alive
    during a layer; that is what made one segment peak at 2.4-4.8 GB in ONNX
    Runtime. Uses the original layer's own weights.
    """

    def __init__(self, mha: nn.MultiheadAttention, chunks: int):
        super().__init__()
        assert mha.batch_first and mha._qkv_same_embed_dim and mha.in_proj_bias is not None
        assert mha.bias_k is None and mha.bias_v is None and not mha.add_zero_attn
        self.mha = mha
        self.chunks = chunks

    def forward(self, query, key, value, attn_mask=None, key_padding_mask=None, need_weights=False, **_):
        assert attn_mask is None and key_padding_mask is None
        mha = self.mha
        B, Lq, E = query.shape
        h = mha.num_heads
        d = E // h
        wq, wk, wv = mha.in_proj_weight.chunk(3)
        bq, bk, bv = mha.in_proj_bias.chunk(3)
        q = F.linear(query, wq, bq).view(B, Lq, h, d).transpose(1, 2)
        k = F.linear(key, wk, bk).view(B, -1, h, d).transpose(1, 2)
        v = F.linear(value, wv, bv).view(B, -1, h, d).transpose(1, 2)
        kt = k.transpose(-2, -1) * (1.0 / math.sqrt(d))
        out = []
        for qc in q.split(math.ceil(Lq / self.chunks), dim=2):
            out.append(torch.softmax(qc @ kt, dim=-1) @ v)
        o = torch.cat(out, dim=2).transpose(1, 2).reshape(B, Lq, E)
        return mha.out_proj(o), None


def chunk_attention(model, chunks: int):
    """Replaces every attention layer of the cross-transformer by ChunkedAttention, in place."""
    n = 0
    for layers in (model.crosstransformer.layers, model.crosstransformer.layers_t):
        for layer in layers:
            for name in ("self_attn", "cross_attn"):
                mha = getattr(layer, name, None)
                if isinstance(mha, nn.MultiheadAttention):
                    setattr(layer, name, ChunkedAttention(mha, chunks))
                    n += 1
    assert n > 0, "no attention layer found"
    return n


class BandedConv2d(nn.Module):
    """
    A stride-1 nn.Conv2d computed a band of output rows (frequencies) at a
    time, from the matching rows of the zero-padded input: the same result.
    ONNX Runtime computes a 3x3 convolution by first unrolling its input 9
    times; for the last decoder's rewrite (48 channels, 512 x 336) that matrix
    alone is 300 MB, and one segment's memory jumped by ~700 MB there. Uses
    the original layer's own weights.
    """

    def __init__(self, conv: nn.Conv2d, budget_mb: float):
        super().__init__()
        assert conv.stride == (1, 1) and conv.dilation == (1, 1) and conv.groups == 1
        assert conv.padding_mode == "zeros"
        self.conv = conv
        self.budget = budget_mb * 2**20

    def forward(self, x):
        c = self.conv
        (kh, kw), (ph, pw) = c.kernel_size, c.padding
        x = F.pad(x, (pw, pw, ph, ph))
        rows = x.shape[2] - kh + 1  # output rows
        cols = x.shape[3] - kw + 1
        unrolled = 4 * c.in_channels * kh * kw * rows * cols  # bytes, whole layer (shapes are fixed when exported)
        step = math.ceil(rows / max(1, math.ceil(unrolled / self.budget)))
        out = []
        for r0 in range(0, rows, step):
            r1 = min(rows, r0 + step)
            out.append(F.conv2d(x[:, :, r0:r1 + kh - 1], c.weight, c.bias))
        return torch.cat(out, dim=2)


def band_decoder_convs(model, budget_mb: float):
    """Replaces the frequency decoders' 3x3 rewrite convolutions by BandedConv2d, in place."""
    n = 0
    for dec in model.decoder:
        conv = dec.rewrite
        if isinstance(conv, nn.Conv2d) and conv.kernel_size[0] > 1:
            dec.rewrite = BandedConv2d(conv, budget_mb)
            n += 1
    assert n > 0, "no decoder convolution found"
    return n


class HTDemucsCore(nn.Module):
    def __init__(self, model):
        super().__init__()
        assert model.cac, "the phone pipeline assumes complex-as-channels"
        assert model.use_train_segment
        self.m = model

    def forward(self, mix, mag):
        """
        mix: (1, 2, L) the segment, L = int(segment * 44100) = 343980
        mag: (1, 4, 2048, T) its spectrogram as channels [ch0 re, ch0 im, ch1 re, ch1 im],
             T = ceil(L / 1024) = 336
        returns
          spec: (1, S, 4, 2048, T) the sources' spectrograms, same channel layout
          wave: (1, S, 2, L) the time branch's sources
        """
        m = self.m
        x = mag
        B, C, Fq, T = x.shape
        length = mix.shape[-1]

        mean = x.mean(dim=(1, 2, 3), keepdim=True)
        std = x.std(dim=(1, 2, 3), keepdim=True)
        x = (x - mean) / (1e-5 + std)

        xt = mix
        meant = xt.mean(dim=(1, 2), keepdim=True)
        stdt = xt.std(dim=(1, 2), keepdim=True)
        xt = (xt - meant) / (1e-5 + stdt)

        saved = []
        saved_t = []
        lengths = []
        lengths_t = []
        for idx, encode in enumerate(m.encoder):
            lengths.append(x.shape[-1])
            inject = None
            if idx < len(m.tencoder):
                lengths_t.append(xt.shape[-1])
                tenc = m.tencoder[idx]
                xt = tenc(xt)
                if not tenc.empty:
                    saved_t.append(xt)
                else:
                    inject = xt
            x = encode(x, inject)
            if idx == 0 and m.freq_emb is not None:
                frs = torch.arange(x.shape[-2], device=x.device)
                emb = m.freq_emb(frs).t()[None, :, :, None].expand_as(x)
                x = x + m.freq_emb_scale * emb
            saved.append(x)

        if m.crosstransformer:
            if m.bottom_channels:
                b, c, f, t = x.shape
                x = rearrange(x, "b c f t-> b c (f t)")
                x = m.channel_upsampler(x)
                x = rearrange(x, "b c (f t)-> b c f t", f=f)
                xt = m.channel_upsampler_t(xt)
            x, xt = m.crosstransformer(x, xt)
            if m.bottom_channels:
                x = rearrange(x, "b c f t-> b c (f t)")
                x = m.channel_downsampler(x)
                x = rearrange(x, "b c (f t)-> b c f t", f=f)
                xt = m.channel_downsampler_t(xt)

        for idx, decode in enumerate(m.decoder):
            skip = saved.pop(-1)
            x, pre = decode(x, skip, lengths.pop(-1))
            offset = m.depth - len(m.tdecoder)
            if idx >= offset:
                tdec = m.tdecoder[idx - offset]
                length_t = lengths_t.pop(-1)
                if tdec.empty:
                    pre = pre[:, :, 0]
                    xt, _ = tdec(pre, None, length_t)
                else:
                    skip = saved_t.pop(-1)
                    xt, _ = tdec(xt, skip, length_t)

        S = len(m.sources)
        x = x.view(B, S, -1, Fq, T)
        x = x * std[:, None] + mean[:, None]
        xt = xt.view(B, S, -1, length)
        xt = xt * stdt[:, None] + meant[:, None]
        return x, xt
