package com.shilapi.xcertplay

import android.opengl.GLES20 as GL
import java.nio.FloatBuffer

/** Holds two full-color frames and one low-resolution texture of displacement estimates. */
internal class CarPlayFrameInterpolator(
    private val motionProgram: Int,
    private val midpointProgram: Int,
    private val copyProgram: Int,
    private val quad: FloatBuffer,
) {
    private val textures = IntArray(3).also { GL.glGenTextures(it.size, it, 0) }
    private val buffer = IntArray(1).also { GL.glGenFramebuffers(it.size, it, 0) }[0]
    private val copyImageLocation = GL.glGetUniformLocation(copyProgram, "image")
    private val copyPointLocation = GL.glGetAttribLocation(copyProgram, "point")
    private val motionOlderLocation = GL.glGetUniformLocation(motionProgram, "older")
    private val motionNewerLocation = GL.glGetUniformLocation(motionProgram, "newer")
    private val motionPixelLocation = GL.glGetUniformLocation(motionProgram, "pixel")
    private val motionPointLocation = GL.glGetAttribLocation(motionProgram, "point")
    private val midpointOlderLocation = GL.glGetUniformLocation(midpointProgram, "older")
    private val midpointNewerLocation = GL.glGetUniformLocation(midpointProgram, "newer")
    private val midpointMotionLocation = GL.glGetUniformLocation(midpointProgram, "motion")
    private val midpointPixelLocation = GL.glGetUniformLocation(midpointProgram, "pixel")
    private val midpointPointLocation = GL.glGetAttribLocation(midpointProgram, "point")
    private var width = 0
    private var height = 0
    private var motionWidth = 0
    private var motionHeight = 0
    private var frameIndex = 0
    private val previous get() = textures[1 - frameIndex]
    private val current get() = textures[frameIndex]

    fun capture(width: Int, height: Int, draw: () -> Unit): Boolean {
        val resized = this.width != width || this.height != height
        if (resized) {
            this.width = width
            this.height = height
            motionWidth = (width + 23) / 24
            motionHeight = (height + 23) / 24
            GL.glActiveTexture(GL.GL_TEXTURE0)
            allocate(textures[0], width, height)
            allocate(textures[1], width, height)
            allocate(textures[2], motionWidth, motionHeight)
        }
        frameIndex = 1 - frameIndex
        target(current, width, height)
        draw()
        return resized
    }

    fun drawOriginal(outputWidth: Int, outputHeight: Int) {
        window(outputWidth, outputHeight)
        GL.glUseProgram(copyProgram)
        bindSampler(copyImageLocation, 0, current)
        drawQuad(copyPointLocation)
    }

    fun drawMidpoint(outputWidth: Int, outputHeight: Int) {
        target(textures[2], motionWidth, motionHeight)
        drawPair(motionProgram, motionOlderLocation, motionNewerLocation, -1, motionPixelLocation, motionPointLocation)
        window(outputWidth, outputHeight)
        drawPair(midpointProgram, midpointOlderLocation, midpointNewerLocation, midpointMotionLocation, midpointPixelLocation, midpointPointLocation)
    }

    private fun drawPair(
        program: Int,
        olderLoc: Int,
        newerLoc: Int,
        motionLoc: Int,
        pixelLoc: Int,
        pointLoc: Int,
    ) {
        GL.glUseProgram(program)
        bindSampler(olderLoc, 0, previous)
        bindSampler(newerLoc, 1, current)
        if (motionLoc >= 0) bindSampler(motionLoc, 2, textures[2])
        if (pixelLoc >= 0) GL.glUniform2f(pixelLoc, 1f / width, 1f / height)
        drawQuad(pointLoc)
        GL.glActiveTexture(GL.GL_TEXTURE0)
    }

    private fun bindSampler(location: Int, unit: Int, texture: Int) {
        GL.glActiveTexture(GL.GL_TEXTURE0 + unit)
        GL.glBindTexture(GL.GL_TEXTURE_2D, texture)
        if (location >= 0) GL.glUniform1i(location, unit)
    }

    private fun allocate(id: Int, width: Int, height: Int) {
        GL.glBindTexture(GL.GL_TEXTURE_2D, id)
        GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MIN_FILTER, GL.GL_LINEAR)
        GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MAG_FILTER, GL.GL_LINEAR)
        GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_S, GL.GL_CLAMP_TO_EDGE)
        GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_T, GL.GL_CLAMP_TO_EDGE)
        GL.glTexImage2D(GL.GL_TEXTURE_2D, 0, GL.GL_RGBA, width, height, 0, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, null)
    }

    private fun target(id: Int, width: Int, height: Int) {
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, buffer)
        GL.glFramebufferTexture2D(GL.GL_FRAMEBUFFER, GL.GL_COLOR_ATTACHMENT0, GL.GL_TEXTURE_2D, id, 0)
        check(GL.glCheckFramebufferStatus(GL.GL_FRAMEBUFFER) == GL.GL_FRAMEBUFFER_COMPLETE) {
            "Frame generation texture unavailable"
        }
        GL.glViewport(0, 0, width, height)
    }

    private fun window(width: Int, height: Int) {
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, 0)
        GL.glViewport(0, 0, width, height)
    }

    private fun drawQuad(point: Int) {
        GL.glEnableVertexAttribArray(point)
        GL.glVertexAttribPointer(point, 2, GL.GL_FLOAT, false, 0, quad)
        GL.glDrawArrays(GL.GL_TRIANGLE_STRIP, 0, 4)
    }
}
