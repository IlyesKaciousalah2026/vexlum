#pragma once

#include <string>

namespace probe {

// Queries every Camera2 device and returns a human-readable report.
// Safe to call from any thread; owns all native resources it creates.
    std::string run_camera_probe();

}  // namespace probe