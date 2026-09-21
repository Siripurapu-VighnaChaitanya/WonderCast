package com.wonder.remote.model

import com.google.gson.annotations.SerializedName

/**
 * Data structures for WebRTC DataChannel messages.
 * Contains normalized percentage coordinates (0.0 to 1.0) to handle screen rotation & scaling.
 */
data class ControlMessage(
    @SerializedName("action") val action: String,
    @SerializedName("x") val x: Float? = null,
    @SerializedName("y") val y: Float? = null,
    @SerializedName("startX") val startX: Float? = null,
    @SerializedName("startY") val startY: Float? = null,
    @SerializedName("endX") val endX: Float? = null,
    @SerializedName("endY") val endY: Float? = null,
    @SerializedName("duration") val duration: Long? = null,
    @SerializedName("key") val key: String? = null,
    @SerializedName("text") val text: String? = null,
    @SerializedName("timestamp") val timestamp: Long? = null
)

/**
 * Sent from Phone to Laptop when window security state or orientation changes.
 */
data class DeviceStateNotification(
    @SerializedName("action") val action: String,
    @SerializedName("isSecure") val isSecure: Boolean? = null,
    @SerializedName("orientation") val orientation: String? = null,
    @SerializedName("width") val width: Int? = null,
    @SerializedName("height") val height: Int? = null
)
