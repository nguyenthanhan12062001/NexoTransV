#ifndef NEXO_EDIT_RENDER_THUMB_STRIP_H
#define NEXO_EDIT_RENDER_THUMB_STRIP_H

#include <cstdint>
#include <functional>
#include <string>
#include <vector>

#include "nexo_edit/status.h"

namespace nexo::edit {

// Extracts scaled thumbnail frames at requested timestamps into outDir as BMP files
// (zero external dependencies; natively decoded by Android BitmapFactory).
Status extractThumbStripFd(
    int fd,
    int64_t offset,
    int64_t length,
    const std::string& sourceId,
    const std::vector<int64_t>& timesUs,
    int32_t maxWidthPx,
    const std::string& outDir,
    const std::function<bool()>& isCancelled,
    const std::function<void(float, const std::string&)>& onProgress,
    std::vector<std::string>& outPaths,
    std::string& errorOut);

}  // namespace nexo::edit

#endif  // NEXO_EDIT_RENDER_THUMB_STRIP_H
