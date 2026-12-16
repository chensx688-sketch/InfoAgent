package com.infoagent.ui.design
/** Runtime preconditions shared by recording the scene and rendering its sampled viewport. */
internal fun canUseDockLayer(width: Float, height: Float, released: Boolean): Boolean =
    !released && width.isFinite() && height.isFinite() && width >= 1f && height >= 1f

internal data class DockEffectRequest(
    val width: Float,
    val height: Float,
    val pressure: Float,
    val dark: Boolean,
)

/**
 * Hardware-effect errors can occur after successful shader construction. If this window's native
 * effect rejects a frame, keep its registered, clear glass and do not retry on every draw.
 */
internal class DockEffectGate<T : Any>(
    private val create: (DockEffectRequest) -> T,
    private val onNativeFailure: (RuntimeException) -> Unit,
) {
    private var rejected = false
    private var lastRequest: DockEffectRequest? = null
    private var lastEffect: T? = null

    fun resolve(request: DockEffectRequest): T? {
        if (rejected || !canUseDockLayer(request.width, request.height, released = false) ||
            !request.pressure.isFinite() || request.pressure !in 0f..1f
        ) return null
        if (lastRequest == request) return lastEffect
        return try {
            create(request).also { effect ->
                lastRequest = request
                lastEffect = effect
            }
        } catch (failure: RuntimeException) {
            rejected = true
            lastRequest = null
            lastEffect = null
            onNativeFailure(failure)
            null
        }
    }
}
