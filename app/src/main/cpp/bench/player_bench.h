#pragma once

#include <string>

namespace onedrop::bench {

// Renders `seconds` of 4 stretched voices as fast as possible; reports the CPU cost.
std::string playerOffline(double seconds, float rate, float semitones);

// Plays 4 stretched voices through Oboe for `seconds`; reports callback load and dropouts.
std::string playerLive(double seconds, float rate, float semitones);

}  // namespace onedrop::bench
