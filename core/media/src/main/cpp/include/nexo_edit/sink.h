#ifndef NEXO_EDIT_SINK_H
#define NEXO_EDIT_SINK_H

#include <cstdint>
#include <string>

namespace nexo::edit {

class EditSink {
public:
    virtual ~EditSink() = default;
    virtual void onProgress(float fraction, const char* stage) = 0;
    virtual bool isCancelled() const = 0;
};

class NoopSink : public EditSink {
public:
    void onProgress(float /*fraction*/, const char* /*stage*/) override {}
    bool isCancelled() const override { return false; }
};

}  // namespace nexo::edit

#endif  // NEXO_EDIT_SINK_H
