package com.framelink.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.webrtc.audio.JavaAudioDeviceModule

class SmokeTest {
    @Test
    fun packageConfigIsValid() {
        assertEquals("com.framelink.app", BuildConfig.APPLICATION_ID)
    }

    @Test
    fun webrtcAudioInjectionApiIsAvailable() {
        val builderMethod = JavaAudioDeviceModule.Builder::class.java.getMethod(
            "setAudioBufferCallback",
            JavaAudioDeviceModule.AudioBufferCallback::class.java
        )
        val recordinglessMethod = JavaAudioDeviceModule::class.java.getMethod(
            "setAudioRecordEnabled",
            Boolean::class.javaPrimitiveType
        )
        assertNotNull(builderMethod)
        assertNotNull(recordinglessMethod)
    }
}
