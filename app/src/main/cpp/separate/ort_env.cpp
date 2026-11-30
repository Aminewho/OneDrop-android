#include "separate/ort_env.h"

#include <algorithm>
#include <cstdio>
#include <functional>
#include <map>
#include <thread>

#if defined(__linux__)
#include <unistd.h>
#endif

namespace onedrop::separate {

namespace {

// CPUs by their maximum frequency (kHz), fastest first. Empty where cpufreq can't be read (the
// PC, where the tests of this code also build).
std::map<long, std::vector<int>, std::greater<>> clusters() {
    std::map<long, std::vector<int>, std::greater<>> result;
#if defined(__linux__)
    const long cpus = sysconf(_SC_NPROCESSORS_CONF);  // all, online or not
    for (long cpu = 0; cpu < cpus; ++cpu) {
        char path[96];
        snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%ld/cpufreq/cpuinfo_max_freq", cpu);
        FILE* f = fopen(path, "r");
        if (!f) continue;
        long khz = 0;
        if (fscanf(f, "%ld", &khz) == 1) result[khz].push_back(int(cpu));
        fclose(f);
    }
#endif
    return result;
}

}  // namespace

std::unique_ptr<Ort::Env> makeOrtEnv(int threads, std::string* error) {
    try {
        Ort::ThreadingOptions pool;
        pool.SetGlobalIntraOpNumThreads(threads > 0 ? threads : fastCores());
        pool.SetGlobalInterOpNumThreads(1);  // sequential execution: the inter-op pool is never used
        auto env = std::make_unique<Ort::Env>(pool, ORT_LOGGING_LEVEL_WARNING, "onedrop");
        // No usage reports to Microsoft: the app sends nothing about its users (its Android
        // package's telemetry starter is also removed, AndroidManifest.xml).
        env->DisableTelemetryEvents();
        return env;
    } catch (const std::exception& e) {
        if (error) *error = std::string("can't start ONNX Runtime: ") + e.what();
        return nullptr;
    }
}

int fastCores() {
    const auto all = clusters();
    if (all.size() <= 1) return int(std::max(1u, std::thread::hardware_concurrency()));
    int fast = 0;
    for (auto it = all.begin(); std::next(it) != all.end(); ++it) fast += int(it->second.size());
    return fast;
}

std::vector<int> efficientCpus() {
    const auto all = clusters();
    if (all.size() <= 1) return {};
    return all.rbegin()->second;
}

}  // namespace onedrop::separate
