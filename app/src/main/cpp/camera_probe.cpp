#include "camera_probe.h"

#include <camera/NdkCameraManager.h>
#include <camera/NdkCameraMetadata.h>
#include <camera/NdkCameraMetadataTags.h>

#include <cstdint>
#include <map>
#include <memory>
#include <optional>
#include <sstream>
#include <utility>
#include <vector>

namespace {

// HAL pixel formats (system/graphics.h). Stream configuration tags use these values.
    constexpr int32_t kFormatJpeg = 0x21;
    constexpr int32_t kFormatYuv420888 = 0x23;
    constexpr int32_t kFormatRawSensor = 0x20;
    constexpr int32_t kFormatPrivate = 0x22;  // Surface-backed streams (preview, video)

// RAII deleters: every NDK handle is freed exactly once, even on early return.
    struct ManagerDeleter {
        void operator()(ACameraManager* m) const { ACameraManager_delete(m); }
    };
    struct IdListDeleter {
        void operator()(ACameraIdList* l) const { ACameraManager_deleteCameraIdList(l); }
    };
    struct MetadataDeleter {
        void operator()(ACameraMetadata* m) const { ACameraMetadata_free(m); }
    };

    using Size = std::pair<int32_t, int32_t>;

    std::string format_name(int32_t format) {
    switch (format) {
    case kFormatRawSensor:  return "RAW_SENSOR (DNG)";
    case kFormatYuv420888:  return "YUV_420_888";
    case kFormatJpeg:       return "JPEG";
    case kFormatPrivate:    return "PRIVATE (preview/video)";
    default: {
    std::ostringstream o;
    o << "format 0x" << std::hex << format;
    return o.str();
}
}
}

std::string hardware_level_name(uint8_t level) {
    switch (level) {
        case ACAMERA_INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED:  return "LIMITED";
        case ACAMERA_INFO_SUPPORTED_HARDWARE_LEVEL_FULL:     return "FULL";
        case ACAMERA_INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY:   return "LEGACY";
        case ACAMERA_INFO_SUPPORTED_HARDWARE_LEVEL_3:        return "LEVEL_3";
        case ACAMERA_INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL: return "EXTERNAL";
        default: return "unknown";
    }
}

std::optional<ACameraMetadata_const_entry> read_entry(const ACameraMetadata* md, uint32_t tag) {
    ACameraMetadata_const_entry e{};
    if (ACameraMetadata_getConstEntry(md, tag, &e) != ACAMERA_OK || e.count == 0) {
        return std::nullopt;
    }
    return e;
}

std::optional<uint8_t> read_u8(const ACameraMetadata* md, uint32_t tag) {
    auto e = read_entry(md, tag);
    if (!e) return std::nullopt;
    return e->data.u8[0];
}

// The manager is passed as non-const because ACameraManager_getCameraCharacteristics requires it.
void report_camera(std::ostringstream& out, ACameraManager* mgr, const char* id) {
    ACameraMetadata* raw = nullptr;
    if (ACameraManager_getCameraCharacteristics(mgr, id, &raw) != ACAMERA_OK || !raw) {
        out << "\nCamera " << id << ": characteristics unavailable\n";
        return;
    }
    std::unique_ptr<ACameraMetadata, MetadataDeleter> md(raw);

    out << "\n--- Camera " << id << " ---\n";

    if (auto facing = read_u8(md.get(), ACAMERA_LENS_FACING)) {
        out << "Facing: " << (*facing == ACAMERA_LENS_FACING_BACK ? "back" : "front/external") << "\n";
    }
    if (auto level = read_u8(md.get(), ACAMERA_INFO_SUPPORTED_HARDWARE_LEVEL)) {
        out << "Hardware level: " << hardware_level_name(*level) << "\n";
    }
    if (auto px = read_entry(md.get(), ACAMERA_SENSOR_INFO_PIXEL_ARRAY_SIZE)) {
        out << "Pixel array: " << px->data.i32[0] << " x " << px->data.i32[1] << "\n";
    }
    if (auto fl = read_entry(md.get(), ACAMERA_LENS_INFO_AVAILABLE_FOCAL_LENGTHS)) {
        out << "Focal lengths (mm):";
        for (uint32_t i = 0; i < fl->count; ++i) out << " " << fl->data.f[i];
        out << "\n";
    }

    // Capabilities: manual sensor control and RAW output are needed for DNG and log work.
    if (auto caps = read_entry(md.get(), ACAMERA_REQUEST_AVAILABLE_CAPABILITIES)) {
        bool manual = false, raw_cap = false;
        for (uint32_t i = 0; i < caps->count; ++i) {
            switch (caps->data.u8[i]) {
                case ACAMERA_REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR: manual = true; break;
                case ACAMERA_REQUEST_AVAILABLE_CAPABILITIES_RAW:           raw_cap = true; break;
                default: break;
            }
        }
        out << "Manual sensor: " << (manual ? "yes" : "no")
            << " | RAW: " << (raw_cap ? "yes" : "no") << "\n";
    }

    // Output stream sizes grouped by format. Input-stream entries (isInput != 0) are skipped.
    // Each entry is four int32 values: format, width, height, isInput.
    std::map<int32_t, std::vector<Size>> sizes;
    if (auto cfg = read_entry(md.get(), ACAMERA_SCALER_AVAILABLE_STREAM_CONFIGURATIONS)) {
        for (uint32_t i = 0; i + 3 < cfg->count; i += 4) {
            const int32_t format = cfg->data.i32[i];
            const int32_t w = cfg->data.i32[i + 1];
            const int32_t h = cfg->data.i32[i + 2];
            const int32_t is_input = cfg->data.i32[i + 3];
            if (is_input == 0) sizes[format].emplace_back(w, h);
        }
    }

    // Minimum frame durations (ns) per format and size, used to derive the maximum frame rate.
    // Each entry is four int64 values: format, width, height, duration.
    std::map<std::pair<int32_t, Size>, int64_t> durations;
    if (auto dur = read_entry(md.get(), ACAMERA_SCALER_AVAILABLE_MIN_FRAME_DURATIONS)) {
        for (uint32_t i = 0; i + 3 < dur->count; i += 4) {
            const auto format = static_cast<int32_t>(dur->data.i64[i]);
            Size s{static_cast<int32_t>(dur->data.i64[i + 1]),
                   static_cast<int32_t>(dur->data.i64[i + 2])};
            durations[{format, s}] = dur->data.i64[i + 3];
        }
    }

    for (const auto& [format, list] : sizes) {
        if (list.empty()) continue;
        Size largest = list.front();
        for (const auto& s : list) {
            if (static_cast<int64_t>(s.first) * s.second > static_cast<int64_t>(largest.first) * largest.second) {
                largest = s;
            }
        }
        out << format_name(format) << ": " << list.size() << " sizes, largest "
            << largest.first << "x" << largest.second;
        auto it = durations.find({format, largest});
        if (it != durations.end() && it->second > 0) {
            out << " @ " << (1'000'000'000.0 / static_cast<double>(it->second)) << " fps";
        }
        out << "\n";
    }
}

}  // namespace

namespace probe {

    std::string run_camera_probe() {
        std::ostringstream out;
        out << "== Camera2 NDK probe ==\n";

        std::unique_ptr<ACameraManager, ManagerDeleter> mgr(ACameraManager_create());
        if (!mgr) {
            out << "ACameraManager_create failed\n";
            return out.str();
        }

        ACameraIdList* raw_ids = nullptr;
        if (ACameraManager_getCameraIdList(mgr.get(), &raw_ids) != ACAMERA_OK || !raw_ids) {
            out << "getCameraIdList failed\n";
            return out.str();
        }
        std::unique_ptr<ACameraIdList, IdListDeleter> ids(raw_ids);

        out << "Cameras found: " << ids->numCameras << "\n";
        for (int i = 0; i < ids->numCameras; ++i) {
            report_camera(out, mgr.get(), ids->cameraIds[i]);
        }
        return out.str();
    }

}  // namespace probe