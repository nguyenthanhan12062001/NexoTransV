#ifndef NEXO_EDIT_JOB_H
#define NEXO_EDIT_JOB_H

#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>

namespace nexo::edit {

class JobToken {
public:
    explicit JobToken(int64_t id) : id_(id) {}

    int64_t id() const { return id_; }
    void cancel() { cancelled_.store(true, std::memory_order_release); }
    bool isCancelled() const { return cancelled_.load(std::memory_order_acquire); }

private:
    int64_t id_;
    std::atomic<bool> cancelled_{false};
};

class JobRegistry {
public:
    std::shared_ptr<JobToken> start(int64_t jobId) {
        std::lock_guard<std::mutex> lock(mutex_);
        auto token = std::make_shared<JobToken>(jobId);
        active_[jobId] = token;
        return token;
    }

    void cancel(int64_t jobId) {
        std::lock_guard<std::mutex> lock(mutex_);
        auto it = active_.find(jobId);
        if (it != active_.end()) {
            it->second->cancel();
        }
    }

    void finish(int64_t jobId) {
        std::lock_guard<std::mutex> lock(mutex_);
        active_.erase(jobId);
    }

    void setLastError(const std::string& error) {
        std::lock_guard<std::mutex> lock(mutex_);
        lastError_ = error;
    }

    std::string lastError() const {
        std::lock_guard<std::mutex> lock(mutex_);
        return lastError_;
    }

private:
    mutable std::mutex mutex_;
    std::unordered_map<int64_t, std::shared_ptr<JobToken>> active_;
    std::string lastError_;
};

}  // namespace nexo::edit

#endif  // NEXO_EDIT_JOB_H
