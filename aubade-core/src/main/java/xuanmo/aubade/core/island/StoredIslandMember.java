package xuanmo.aubade.core.island;

import java.util.UUID;
import xuanmo.arcartxsuite.api.aubade.island.*;

public final class StoredIslandMember extends IslandMember {
  private final long joinedAt;

  public StoredIslandMember(UUID player, Role role, long joinedAt) {
    super(player, role);
    this.joinedAt = joinedAt;
  }

  @Override
  public long getJoinedTime() {
    return joinedAt;
  }
}
