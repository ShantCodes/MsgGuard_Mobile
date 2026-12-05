package com.example.msgguard.data.repository

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.example.msgguard.domain.repository.SmsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Implementation of SmsRepository using ONNX Runtime.
 *
 * The model is extracted to the app cache and opened by path instead of readBytes().
 * This avoids keeping a second, full in-memory copy of the model while ONNX Runtime
 * loads it. A single session is shared by background workers to avoid duplicate
 * native model allocations.
 */
class SmsRepositoryImpl(context: Context) : SmsRepository {
    private val applicationContext = context.applicationContext
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()

    private val session: OrtSession
        get() = getOrCreateSession()

    override suspend fun isSpam(content: String): Boolean = withContext(Dispatchers.IO) {
        val activeSession = session
        val inputNames = activeSession.inputNames
        check(inputNames.isNotEmpty()) { "The ONNX model has no input tensor." }

        val inputTensor = OnnxTensor.createTensor(
            env,
            arrayOf(content),
            longArrayOf(1, 1)
        )

        try {
            val results = activeSession.run(mapOf(inputNames.first() to inputTensor))
            try {
                val output = results[0].value
                when (output) {
                    is LongArray -> output.firstOrNull() == 0L
                    is IntArray -> output.firstOrNull() == 0
                    else -> error("Unexpected ONNX output type: ${output.javaClass.simpleName}")
                }
            } finally {
                results.close()
            }
        } finally {
            inputTensor.close()
        }
    }

    private fun getOrCreateSession(): OrtSession = synchronized(SESSION_LOCK) {
        sharedSession ?: createSession().also { sharedSession = it }
    }

    private fun createSession(): OrtSession {
        val modelFile = File(applicationContext.cacheDir, MODEL_FILE_NAME)
        if (!modelFile.exists() || modelFile.length() == 0L) {
            val temporaryFile = File(applicationContext.cacheDir, "$MODEL_FILE_NAME.tmp")
            temporaryFile.delete()
            applicationContext.assets.open(MODEL_ASSET_NAME).use { input ->
                temporaryFile.outputStream().use { output -> input.copyTo(output) }
            }
            if (!temporaryFile.renameTo(modelFile)) {
                temporaryFile.copyTo(modelFile, overwrite = true)
                temporaryFile.delete()
            }
        }

        val options = OrtSession.SessionOptions()
        return try {
            // Keep ONNX Runtime from creating a large CPU thread pool on mobile devices.
            options.setIntraOpNumThreads(1)
            options.setInterOpNumThreads(1)
            env.createSession(modelFile.absolutePath, options)
        } finally {
            options.close()
        }
    }

    private companion object {
        const val MODEL_ASSET_NAME = "sms_model.onnx"
        const val MODEL_FILE_NAME = "sms_model.onnx"
        val SESSION_LOCK = Any()

        @Volatile
        var sharedSession: OrtSession? = null
    }
}
