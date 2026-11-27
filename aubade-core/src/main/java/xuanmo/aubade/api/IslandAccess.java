package xuanmo.aubade.api;

import java.util.Optional;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;

/** Bukkit service for location-scoped island identity and permissions. Call on the server thread. */
public interface IslandAccess {
    record Mount(UUID islandId, UUID owner, World world, int centerX, int centerY, int centerZ,
                 int radius) {
        public Location origin() {
            return new Location(world, centerX, centerY, centerZ);
        }

        public boolean contains(Location location) {
            if (location == null || location.getWorld() != world) return false;
            double x = location.getX() - centerX;
            double z = location.getZ() - centerZ;
            return x >= -radius && x < radius && z >= -radius && z < radius;
        }
    }

    Optional<UUID> islandAt(Location location);
    boolean mayOperate(UUID player, Location location);
    /** Looks up a live, usable area without loading or restoring an island. */
    Optional<Mount> mountedAt(Location location);
}
