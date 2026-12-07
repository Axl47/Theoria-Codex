package com.theoriacodex.app.vision

import android.graphics.Bitmap
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.io.File

class PictureAnalysis(val embedding: FloatArray, val scores: FloatArray)

interface PictureModel : AutoCloseable {
    fun analyze(picture: Bitmap): PictureAnalysis
}

class WdTaggerRunner(modelFile: File, private val vocabularySize: Int, threads: Int = DEFAULT_THREADS) : PictureModel {
    private val session = LiteRtSession(modelFile, threads)
    private val preprocessor = PicturePreprocessor()

    override fun analyze(picture: Bitmap): PictureAnalysis {
        val input = readInput { preprocessor.input(picture) }
        val read = session.run { it.writeFloat(input) }
        val scores = read.single { it.size == vocabularySize }
        val embedding = read.single { it !== scores }
        return PictureAnalysis(embedding, scores)
    }

    override fun close() = session.close()

    companion object {
        const val DEFAULT_THREADS = 4
    }
}

internal class LiteRtSession(modelFile: File, threads: Int) : AutoCloseable {
    private val environment = Environment.create()
    private val model: CompiledModel
    private val inputs: List<TensorBuffer>
    private val outputs: List<TensorBuffer>

    init {
        val options = CompiledModel.Options(Accelerator.CPU).apply { cpuOptions = CompiledModel.CpuOptions(threads, null, null) }
        model = try {
            CompiledModel.create(modelFile.path, options, environment)
        } catch (error: Exception) {
            environment.close()
            throw error
        }
        inputs = try {
            model.createInputBuffers()
        } catch (error: Exception) {
            model.close()
            environment.close()
            throw error
        }
        try {
            outputs = model.createOutputBuffers()
        } catch (error: Exception) {
            inputs.forEach(TensorBuffer::close)
            model.close()
            environment.close()
            throw error
        }
    }

    fun run(write: (TensorBuffer) -> Unit): List<FloatArray> {
        write(inputs.single())
        model.run(inputs, outputs)
        return outputs.map(TensorBuffer::readFloat)
    }

    override fun close() {
        (inputs + outputs).forEach(TensorBuffer::close)
        model.close()
        environment.close()
    }
}
