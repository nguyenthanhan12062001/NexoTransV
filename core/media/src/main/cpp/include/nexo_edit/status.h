#ifndef NEXO_EDIT_STATUS_H
#define NEXO_EDIT_STATUS_H

#include <cstdint>

namespace nexo::edit {

enum class Status : int32_t {
    Ok = 0,
    Cancelled = 1,
    Unsupported = 2,
    IoError = 3,
    CodecError = 4,
    GlError = 5,
    InvalidPlan = 6,
};

inline const char* statusName(Status s) {
    switch (s) {
        case Status::Ok: return "OK";
        case Status::Cancelled: return "CANCELLED";
        case Status::Unsupported: return "UNSUPPORTED";
        case Status::IoError: return "IO_ERROR";
        case Status::CodecError: return "CODEC_ERROR";
        case Status::GlError: return "GL_ERROR";
        case Status::InvalidPlan: return "INVALID_PLAN";
    }
    return "UNKNOWN";
}

}  // namespace nexo::edit

#endif  // NEXO_EDIT_STATUS_H
