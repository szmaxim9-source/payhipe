package payhype.mixin;

import net.minecraft.client.render.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import payhype.PayHype;

/** Shakes the camera view only. Your real aim is never changed. */
@Mixin(Camera.class)
public abstract class CameraMixin {
    @Shadow protected abstract void setRotation(float yaw, float pitch);
    @Shadow public abstract float getYaw();
    @Shadow public abstract float getPitch();

    @Inject(method = "update", at = @At("TAIL"))
    private void payhype$shake(CallbackInfo ci) {
        float s = PayHype.shake();
        if (s <= 0) return;
        // smooth waves instead of random jumps
        double t = System.nanoTime() / 1e9;
        setRotation(getYaw() + (float) (Math.sin(t * 37) + Math.sin(t * 23)) * s * 0.25f,
                    getPitch() + (float) (Math.sin(t * 31) + Math.sin(t * 19)) * s * 0.25f);
    }
}
