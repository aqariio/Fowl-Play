package aqario.fowlplay.common.entity.ai.brain.behaviour;

import aqario.fowlplay.common.entity.ai.navigation.BirdRandomPos;
import aqario.fowlplay.common.entity.bird.FlyingBirdEntity;
import aqario.fowlplay.common.util.CylindricalRadius;
import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import net.minecraft.world.phys.Vec3;
import net.tslat.smartbrainlib.api.core.behaviour.ExtendedBehaviour;

import java.util.List;

/**
 * A collection of behaviours that control the flying behaviour of birds.
 */
public class FlightBehaviours {
    private static final CylindricalRadius FALL_RECOVERY_RANGE = new CylindricalRadius(16, 8);
    private static final int FALL_RECOVERY_RETRY_COOLDOWN = 10;

    public static <E extends FlyingBirdEntity> ExtendedBehaviour<E> stopFlying() {
        return new AnonymousBehaviour<>(
            bird -> {
                bird.stopFlying();
                return true;
            }
        );
    }

    public static <E extends FlyingBirdEntity> ExtendedBehaviour<E> stopFalling() {
        return new ExtendedBehaviour<E>() {
            @Override
            protected List<Pair<MemoryModuleType<?>, MemoryStatus>> getMemoryRequirements() {
                return List.of();
            }

            @Override
            protected void start(E bird) {
                Vec3 target = BirdRandomPos.getAir(bird, FALL_RECOVERY_RANGE);
                if(target != null) {
                    bird.startFlyingAlongPath(
                        bird.createFlightPath(BlockPos.containing(target), 0),
                        1.0
                    );
                }
            }
        }
            .startCondition(bird -> bird.fallDistance > 1 && bird.canStartFlying())
            .cooldownFor(bird -> FALL_RECOVERY_RETRY_COOLDOWN);
    }
}
