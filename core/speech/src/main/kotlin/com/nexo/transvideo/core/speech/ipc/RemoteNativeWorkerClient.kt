package com.nexo.transvideo.core.speech.ipc

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Abstraction for executing IPC requests against the isolated :native process.
 * Allows deterministic unit/Robolectric testing of crash recovery, cancellation, and progress.
 */
interface NativeWorkerClient {
    suspend fun execute(
        command: Int,
        payloadJson: String,
        onProgress: ((fraction: Float, message: String) -> Unit)? = null,
        onRequestIdAssigned: ((Long) -> Unit)? = null,
    ): Result<String>

    fun cancel(requestId: Long)
    fun releaseTtsModel()
}

/**
 * Resilient Messenger IPC client for [NativeWorkerService] (`:native` process).
 * Automatically detects process death via [IBinder.DeathRecipient] and [ServiceConnection.onServiceDisconnected],
 * immediately fails all in-flight calls with a clear Vietnamese error message, and rebinds to restart `:native`.
 */
class RemoteNativeWorkerClient(
    private val context: Context,
    private val bindTimeoutMs: Long = 10_000L,
) : NativeWorkerClient {

    private data class PendingRequest(
        val deferred: CompletableDeferred<Result<String>>,
        val onProgress: ((Float, String) -> Unit)?,
    )

    private val tag = "RemoteNativeWorker"
    private val appContext = context.applicationContext
    private val nextRequestId = AtomicLong(1L)
    private val pending = ConcurrentHashMap<Long, PendingRequest>()
    private val connectionLock = Any()
    private val isBound = AtomicBoolean(false)
    private val rebindAttempt = AtomicInteger(0)

    @Volatile
    private var serviceMessenger: Messenger? = null

    @Volatile
    private var serviceBinder: IBinder? = null

    @Volatile
    private var connectWaiter: CompletableDeferred<Messenger?>? = null

    private val handlerThread = HandlerThread("nexo-native-ipc").apply { start() }
    private val replyHandler = object : Handler(handlerThread.looper) {
        override fun handleMessage(msg: Message) {
            val data = msg.data ?: return
            val reqId = data.getLong(NativeWorkerProtocol.KEY_REQUEST_ID, -1L)
            val entry = pending[reqId] ?: return

            when (msg.what) {
                NativeWorkerProtocol.MSG_PROGRESS -> {
                    val frac = data.getFloat(NativeWorkerProtocol.KEY_PROGRESS_FRACTION, 0f)
                    val label = data.getString(NativeWorkerProtocol.KEY_PROGRESS_MESSAGE).orEmpty()
                    entry.onProgress?.invoke(frac, label)
                }

                NativeWorkerProtocol.MSG_RESULT -> {
                    val payload = data.getString(NativeWorkerProtocol.KEY_PAYLOAD_JSON).orEmpty()
                    if (pending.remove(reqId, entry)) {
                        entry.deferred.complete(Result.success(payload))
                    }
                }

                NativeWorkerProtocol.MSG_ERROR -> {
                    val errMsg = data.getString(NativeWorkerProtocol.KEY_ERROR_MESSAGE)
                        ?.takeIf { it.isNotBlank() }
                        ?: "Lỗi xử lý trong tiến trình AI native."
                    if (pending.remove(reqId, entry)) {
                        entry.deferred.complete(Result.failure(IllegalStateException(errMsg)))
                    }
                }
            }
        }
    }
    private val replyMessenger = Messenger(replyHandler)

    private val deathRecipient = IBinder.DeathRecipient {
        Log.e(tag, ":native binder died unexpectedly")
        handleProcessDeathAndRestart()
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service == null) return
            rebindAttempt.set(0)
            val messenger = Messenger(service)
            val waiterToComplete: CompletableDeferred<Messenger?>?
            synchronized(connectionLock) {
                serviceBinder = service
                serviceMessenger = messenger
                waiterToComplete = connectWaiter
                connectWaiter = null
            }
            runCatching { service.linkToDeath(deathRecipient, 0) }
            waiterToComplete?.complete(messenger)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(tag, ":native service disconnected")
            handleProcessDeathAndRestart()
        }

        override fun onBindingDied(name: ComponentName?) {
            Log.w(tag, ":native binding died")
            handleProcessDeathAndRestart()
        }

        override fun onNullBinding(name: ComponentName?) {
            Log.e(tag, ":native returned null binding")
            handleProcessDeathAndRestart()
        }
    }

    override suspend fun execute(
        command: Int,
        payloadJson: String,
        onProgress: ((fraction: Float, message: String) -> Unit)?,
        onRequestIdAssigned: ((Long) -> Unit)?,
    ): Result<String> {
        val messenger = ensureConnected()
            ?: return Result.failure(IllegalStateException(NativeWorkerProtocol.BIND_ERROR_MESSAGE))

        val reqId = nextRequestId.getAndIncrement()
        onRequestIdAssigned?.invoke(reqId)
        val deferred = CompletableDeferred<Result<String>>()
        val entry = PendingRequest(deferred, onProgress)
        pending[reqId] = entry

        val msg = Message.obtain(null, command).apply {
            replyTo = replyMessenger
            data = Bundle().apply {
                putLong(NativeWorkerProtocol.KEY_REQUEST_ID, reqId)
                putString(NativeWorkerProtocol.KEY_PAYLOAD_JSON, payloadJson)
            }
        }

        try {
            messenger.send(msg)
        } catch (ex: RemoteException) {
            Log.e(tag, "IPC send failed for req=$reqId: ${ex.message}")
            pending.remove(reqId, entry)
            handleProcessDeathAndRestart()
            return Result.failure(IllegalStateException(NativeWorkerProtocol.CRASH_ERROR_MESSAGE, ex))
        }

        return try {
            deferred.await()
        } finally {
            pending.remove(reqId, entry)
        }
    }

    override fun cancel(requestId: Long) {
        if (requestId <= 0L) return
        val msg = Message.obtain(null, NativeWorkerProtocol.MSG_CANCEL).apply {
            data = Bundle().apply {
                putLong(NativeWorkerProtocol.KEY_REQUEST_ID, requestId)
            }
        }
        val messenger = serviceMessenger
        if (messenger != null) {
            try {
                messenger.send(msg)
            } catch (ex: RemoteException) {
                Log.w(tag, "IPC cancel failed for req=$requestId: ${ex.message}")
                handleProcessDeathAndRestart()
                return
            }
        }
        replyHandler.postDelayed({
            pending.remove(requestId)?.deferred?.complete(
                Result.failure(IllegalStateException("Đã hủy tác vụ native."))
            )
        }, 1_500L)
    }

    override fun releaseTtsModel() {
        val messenger = serviceMessenger ?: return
        val msg = Message.obtain(null, NativeWorkerProtocol.MSG_TTS_RELEASE)
        try {
            messenger.send(msg)
        } catch (_: RemoteException) {
            handleProcessDeathAndRestart()
        }
    }

    private suspend fun ensureConnected(): Messenger? {
        serviceMessenger?.let { existing ->
            if (serviceBinder?.isBinderAlive == true) return existing
        }

        val waiter: CompletableDeferred<Messenger?> = synchronized(connectionLock) {
            serviceMessenger?.let { existing ->
                if (serviceBinder?.isBinderAlive == true) return existing
            }
            val currentWaiter = connectWaiter
            if (currentWaiter != null && currentWaiter.isActive) {
                currentWaiter
            } else {
                val created = CompletableDeferred<Messenger?>()
                connectWaiter = created
                bindInternal()
                created
            }
        }

        return withTimeoutOrNull(bindTimeoutMs) { waiter.await() }
    }

    private fun bindInternal() {
        try {
            val intent = Intent(appContext, NativeWorkerService::class.java)
            val ok = appContext.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
            isBound.set(ok)
            if (!ok) {
                Log.e(tag, "bindService returned false for NativeWorkerService")
                synchronized(connectionLock) {
                    connectWaiter?.complete(null)
                    connectWaiter = null
                }
            }
        } catch (t: Throwable) {
            Log.e(tag, "bindService exception: ${t.message}")
            isBound.set(false)
            synchronized(connectionLock) {
                connectWaiter?.complete(null)
                connectWaiter = null
            }
        }
    }

    private fun handleProcessDeathAndRestart() {
        val staleBinder: IBinder?
        val staleWaiter: CompletableDeferred<Messenger?>?
        synchronized(connectionLock) {
            staleBinder = serviceBinder
            serviceBinder = null
            serviceMessenger = null
            staleWaiter = connectWaiter
            connectWaiter = null
        }
        staleBinder?.let { runCatching { it.unlinkToDeath(deathRecipient, 0) } }
        staleWaiter?.complete(null)

        failAllPending(NativeWorkerProtocol.CRASH_ERROR_MESSAGE)

        if (isBound.getAndSet(false)) {
            runCatching { appContext.unbindService(serviceConnection) }
        }

        val attempt = rebindAttempt.incrementAndGet()
        val delayMs = when (attempt) {
            1 -> 300L
            2 -> 1_000L
            else -> 3_000L
        }
        replyHandler.postDelayed({
            synchronized(connectionLock) {
                if (serviceMessenger == null) {
                    bindInternal()
                }
            }
        }, delayMs)
    }

    private fun failAllPending(message: String) {
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            iterator.remove()
            entry.value.deferred.complete(Result.failure(IllegalStateException(message)))
        }
    }
}
