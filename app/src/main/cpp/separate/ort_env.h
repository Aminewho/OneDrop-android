#pragma once

#include <memory>
#include <string>
#include <vector>

#include <onnxruntime_cxx_api.h>

namespace onedrop::separate {

// ONNX Runtime has one environment per process, and the first one made sets its thread pool for
// everyone. The app makes it once, with this, and hands it to every model (the separation, the
// chords): one global intra-op pool, which their sessions share (DisablePerSessionThreads).
//
// threads 0: the fast cores (fastCores()). On the Galaxy A56, all 8 cores were slower and hotter
// than the 4 fast ones (179 s against 158 s a song): the efficient cores hold the fast ones back
// at every synchronization. Returns null and sets `error` on failure.
std::unique_ptr<Ort::Env> makeOrtEnv(int threads, std::string* error);

// Cores outside the slowest cluster (as the app's DeviceInfo.bigCores()), or all if there's one.
int fastCores();
// CPUs of the slowest cluster (empty if all cores are alike).
std::vector<int> efficientCpus();

}  // namespace onedrop::separate
