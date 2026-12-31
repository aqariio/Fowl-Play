package aqario.fowlplay.common.entity.ai.brain.behaviour;

import aqario.fowlplay.common.entity.ai.navigation.FlightNavigation;
import aqario.fowlplay.common.entity.bird.BirdEntity;
import aqario.fowlplay.common.entity.bird.FlyingBirdEntity;
import aqario.fowlplay.common.util.BirdUtils;
import aqario.fowlplay.core.FPMemoryTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;
import net.tslat.smartbrainlib.api.core.behaviour.custom.move.MoveToWalkTarget;
import org.jetbrains.annotations.Nullable;

public class BirdMoveToWalkTarget<E extends BirdEntity> extends MoveToWalkTarget<E> {
    private static final int REPATH_INTERVAL_TICKS = 10;
    private static final int MIN_PATH_LIFETIME_TICKS = 10;
    private static final int FAILED_PATH_COOLDOWN_MIN = 20;
    private static final int FAILED_PATH_COOLDOWN_RANGE = 20;
    private static final int SHORT_RETRY_COOLDOWN_MIN = 10;
    private static final int AVOID_RETRY_COOLDOWN_MIN = 5;
    private static final int SHORT_RETRY_COOLDOWN_RANGE = 10;

    private boolean flyAlongPath;
    private boolean currentPathCanReach;
    private long lastPathAttemptTime = -1L;
    @Nullable
    private BlockPos lastFailedTargetPos;
    private long failedTargetRetryAfter;

    @Override
    protected boolean checkExtraStartConditions(ServerLevel level, E entity) {
        WalkTarget walkTarget = entity.getMemoryOrNull(MemoryModuleType.WALK_TARGET);
        if(walkTarget == null) {
            return false;
        }

        long gameTime = level.getGameTime();
        if(this.hasReachedTarget(entity, walkTarget)) {
            entity.clearMemory(MemoryModuleType.WALK_TARGET);
            entity.clearMemory(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);
            this.clearFailedTarget();
            return false;
        }

        BlockPos targetPos = walkTarget.getTarget().currentBlockPosition();
        if(this.isTargetOnFailureCooldown(targetPos, gameTime)) {
            entity.clearMemory(MemoryModuleType.WALK_TARGET);
            return false;
        }

        this.lastPathAttemptTime = gameTime;
        if(this.attemptNewPath(entity, walkTarget, false)) {
            this.lastTargetPos = targetPos;
            this.currentPathCanReach = this.path != null && this.path.canReach();
            if(this.currentPathCanReach) {
                this.clearFailedTarget();
            }
            return true;
        }

        this.recordFailedPath(entity, targetPos, gameTime);
        entity.clearMemory(MemoryModuleType.WALK_TARGET);
        return false;
    }

    @Override
    protected boolean attemptNewPath(E entity, WalkTarget walkTarget, boolean reachedCurrentTarget) {
        this.flyAlongPath = false;
        if(reachedCurrentTarget) {
            this.path = null;
            entity.clearMemory(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);
            return false;
        }

        BlockPos targetPos = walkTarget.getTarget().currentBlockPosition();
        if(!entity.level().isLoaded(targetPos)) {
            this.path = null;
            return false;
        }

        if(entity instanceof FlyingBirdEntity bird) {
            if(bird.isFlying()) {
                return this.attemptFlightPath(entity, bird, walkTarget, false);
            }
            if(bird.canStartFlying()
                && this.shouldPreferFlight(bird, targetPos, walkTarget.getTarget().currentPosition())
            ) {
                if(this.attemptFlightPath(entity, bird, walkTarget, true)) {
                    return true;
                }
                if(!BirdUtils.shouldLandAtDestination(bird, targetPos)) {
                    return false;
                }
                return this.attemptGroundPath(entity, walkTarget, false);
            }
        }

        return this.attemptGroundPath(entity, walkTarget, true);
    }

    private boolean shouldPreferFlight(FlyingBirdEntity bird, BlockPos targetPos, Vec3 targetVec) {
        return !BirdUtils.shouldLandAtDestination(bird, targetPos)
            || BirdUtils.shouldFlyFromAvoidTarget(bird)
            || BirdUtils.isOutsideWalkRange(bird, targetVec);
    }

    private boolean attemptFlightPath(E entity, FlyingBirdEntity bird, WalkTarget walkTarget, boolean startFlight) {
        Path flightPath = bird.createFlightPath(walkTarget.getTarget().currentBlockPosition(), 0);
        this.speedModifier = walkTarget.getSpeedModifier();

        if(flightPath != null && flightPath.canReach()) {
            this.path = flightPath;
            this.flyAlongPath = startFlight;
            entity.clearMemory(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);
            return true;
        }

        this.markCantReach(entity);

        if(!startFlight && flightPath != null && this.hasProgressingPath(entity, flightPath, true)) {
            this.path = flightPath;
            this.flyAlongPath = false;
            return true;
        }

        this.path = null;
        this.flyAlongPath = false;
        return false;
    }

    private boolean attemptGroundPath(E entity, WalkTarget walkTarget, boolean allowFlightFallback) {
        BlockPos targetPos = walkTarget.getTarget().currentBlockPosition();
        Path groundPath = entity.getNavigation().createPath(targetPos, 0);
        this.speedModifier = walkTarget.getSpeedModifier();

        if(groundPath != null && groundPath.canReach()) {
            this.path = groundPath;
            this.flyAlongPath = false;
            entity.clearMemory(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);
            return true;
        }

        if(allowFlightFallback
            && entity instanceof FlyingBirdEntity bird
            && bird.canStartFlying()
            && this.attemptFlightPath(entity, bird, walkTarget, true)
        ) {
            return true;
        }

        this.markCantReach(entity);

        if(groundPath != null && this.hasProgressingPath(entity, groundPath, false)) {
            this.path = groundPath;
            this.flyAlongPath = false;
            return true;
        }

        if(groundPath == null) {
            Vec3 newTargetPos = DefaultRandomPos.getPosTowards(
                entity,
                10,
                7,
                Vec3.atBottomCenterOf(targetPos),
                Mth.HALF_PI
            );
            if(newTargetPos != null) {
                Path fallbackPath = entity.getNavigation().createPath(
                    newTargetPos.x(),
                    newTargetPos.y(),
                    newTargetPos.z(),
                    0
                );
                if(fallbackPath != null
                    && (fallbackPath.canReach() || this.hasProgressingPath(entity, fallbackPath, false))
                ) {
                    this.path = fallbackPath;
                    this.flyAlongPath = false;
                    return true;
                }
            }
        }

        this.path = null;
        this.flyAlongPath = false;
        return false;
    }

    private boolean hasProgressingPath(E entity, Path candidate, boolean isFlightPath) {
        if(candidate.getNodeCount() <= 1) {
            return false;
        }
        Node endNode = candidate.getEndNode();
        if(endNode == null) {
            return false;
        }
        BlockPos endPos = endNode.asBlockPos();
        if(isFlightPath) {
            return !entity.position().closerThan(Vec3.atBottomCenterOf(endPos), FlightNavigation.NODE_REACH_RADIUS);
        }
        return !endPos.equals(entity.blockPosition());
    }

    @Override
    protected void startOnNewPath(E entity) {
        if(this.flyAlongPath && entity instanceof FlyingBirdEntity flyingBird) {
            this.flyAlongPath = false;
            if(flyingBird.startFlyingAlongPath(this.path, this.speedModifier)) {
                entity.setMemory(MemoryModuleType.PATH, this.path);
            }
            else {
                this.path = null;
                entity.clearMemory(MemoryModuleType.PATH);
            }
            return;
        }
        this.flyAlongPath = false;
        super.startOnNewPath(entity);
    }

    @Override
    protected void tick(E entity) {
        Path currentPath = entity.getNavigation().getPath();
        if(this.path != currentPath) {
            this.path = currentPath;
            if(currentPath != null) {
                entity.setMemory(MemoryModuleType.PATH, currentPath);
            }
            else {
                entity.clearMemory(MemoryModuleType.PATH);
            }
        }

        if(currentPath == null || this.lastTargetPos == null) {
            return;
        }

        WalkTarget walkTarget = entity.getMemoryOrNull(MemoryModuleType.WALK_TARGET);
        if(walkTarget == null) {
            return;
        }

        long gameTime = entity.level().getGameTime();
        if(this.lastPathAttemptTime >= 0L && gameTime - this.lastPathAttemptTime < REPATH_INTERVAL_TICKS) {
            return;
        }

        BlockPos targetPos = walkTarget.getTarget().currentBlockPosition();
        if(targetPos.distSqr(this.lastTargetPos) <= 4 || this.isTargetOnFailureCooldown(targetPos, gameTime)) {
            return;
        }

        Path previousPath = this.path;
        boolean previousFlyAlongPath = this.flyAlongPath;
        this.lastPathAttemptTime = gameTime;

        if(this.attemptNewPath(entity, walkTarget, this.hasReachedTarget(entity, walkTarget))) {
            this.lastTargetPos = targetPos;
            this.currentPathCanReach = this.path != null && this.path.canReach();
            if(this.currentPathCanReach) {
                this.clearFailedTarget();
            }
            this.startOnNewPath(entity);
        }
        else {
            this.path = previousPath;
            this.flyAlongPath = previousFlyAlongPath;
            this.recordFailedTarget(entity, targetPos, gameTime);
        }
    }

    @Override
    protected void stop(E entity) {
        WalkTarget walkTarget = entity.getMemoryOrNull(MemoryModuleType.WALK_TARGET);
        long gameTime = entity.level().getGameTime();
        boolean reached = walkTarget == null || this.hasReachedTarget(entity, walkTarget);
        boolean shortUnfinishedPath = !reached
            && this.lastPathAttemptTime >= 0L
            && (gameTime - this.lastPathAttemptTime) < MIN_PATH_LIFETIME_TICKS;

        if(reached || (!entity.getNavigation().isStuck() && this.currentPathCanReach && !shortUnfinishedPath)) {
            this.cooldownFinishedAt = 0;
        }
        else {
            BlockPos failedPos = walkTarget.getTarget().currentBlockPosition();
            if(entity.getNavigation().isStuck() || !this.currentPathCanReach) {
                this.recordFailedPath(entity, failedPos, gameTime);
            }
            else {
                this.cooldownFinishedAt = gameTime + this.getShortRetryCooldown(entity);
            }
        }

        entity.getNavigation().stop();
        entity.clearMemory(MemoryModuleType.WALK_TARGET);
        entity.clearMemory(MemoryModuleType.PATH);

        this.path = null;
        this.flyAlongPath = false;
        this.currentPathCanReach = false;
    }

    private void markCantReach(E entity) {
        if(!entity.isMemoryPresent(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE)) {
            entity.setMemory(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE, entity.level().getGameTime());
        }
    }

    private void recordFailedTarget(E entity, BlockPos targetPos, long gameTime) {
        this.markCantReach(entity);
        this.lastFailedTargetPos = targetPos.immutable();
        this.failedTargetRetryAfter = gameTime + FAILED_PATH_COOLDOWN_MIN
            + entity.getRandom().nextInt(FAILED_PATH_COOLDOWN_RANGE);
    }

    private void recordFailedPath(E entity, BlockPos targetPos, long gameTime) {
        this.recordFailedTarget(entity, targetPos, gameTime);
        this.cooldownFinishedAt = gameTime + this.getShortRetryCooldown(entity);
    }

    private int getShortRetryCooldown(E entity) {
        int base = entity.isMemoryPresent(MemoryModuleType.AVOID_TARGET)
            && entity.isMemoryPresent(FPMemoryTypes.IS_AVOIDING.get())
            ? AVOID_RETRY_COOLDOWN_MIN
            : SHORT_RETRY_COOLDOWN_MIN;
        return base + entity.getRandom().nextInt(SHORT_RETRY_COOLDOWN_RANGE);
    }

    private boolean isTargetOnFailureCooldown(BlockPos targetPos, long gameTime) {
        return this.lastFailedTargetPos != null
            && gameTime < this.failedTargetRetryAfter
            && targetPos.distSqr(this.lastFailedTargetPos) <= 4;
    }

    private void clearFailedTarget() {
        this.lastFailedTargetPos = null;
        this.failedTargetRetryAfter = 0L;
    }
}
