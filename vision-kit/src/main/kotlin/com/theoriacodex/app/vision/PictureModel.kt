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
    private val preprocessor = PicturePreprocessor()
    private val session = LiteRtSession(modelFile, threads)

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
        val acquired = mutableListOf<() -> Unit>(environment::close)
        try {
            val options = CompiledModel.Options(Accelerator.CPU).apply { cpuOptions = CompiledModel.CpuOptions(threads, null, null) }
            model = CompiledModel.create(modelFile.path, options, environment).also { acquired.add(0, it::close) }
            inputs = model.createInputBuffers().also { buffers -> acquired.addAll(0, buffers.map { buffer -> buffer::close }) }
            outputs = model.createOutputBuffers()
        } catch (error: Throwable) {
            runCatching { closeEach(acquired) }.exceptionOrNull()?.let(error::addSuppressed)
            throw error
        }
    }

    fun run(write: (TensorBuffer) -> Unit): List<FloatArray> {
        write(inputs.single())
        model.run(inputs, outputs)
        return outputs.map(TensorBuffer::readFloat)
    }

    override fun close() = closeEach((inputs + outputs).map { buffer -> buffer::close } + model::close + environment::close)

    private fun closeEach(steps: List<() -> Unit>) {
        var failure: Throwable? = null
        for (step in steps) {
            try {
                step()
            } catch (error: Throwable) {
                failure?.addSuppressed(error) ?: run { failure = error }
            }
        }
        failure?.let { throw it }
    }
}
