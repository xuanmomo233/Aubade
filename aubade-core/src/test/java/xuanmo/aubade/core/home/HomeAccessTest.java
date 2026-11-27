package xuanmo.aubade.core.home;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import xuanmo.arcartxsuite.api.aubade.island.*;

class HomeAccessTest {
  private Island island() {
    var i = new Island(UUID.randomUUID(), UUID.randomUUID(), null, 96, 336, null, null);
    i.setLocked(true);
    return i;
  }

  @Test
  void privateHomeAllowsMembersAndOperators() {
    Island i = island();
    UUID member = UUID.randomUUID(), operator = UUID.randomUUID();
    i.getMembers().put(member, new IslandMember(member, Role.MEMBER));
    i.getMembers().put(operator, new IslandMember(operator, Role.SUB_OWNER));
    assertTrue(HomeService.canVisit(i, member));
    assertFalse(HomeService.canManage(i, member));
    assertTrue(HomeService.canVisit(i, operator));
    assertTrue(HomeService.canManage(i, operator));
    assertFalse(HomeService.canVisit(i, UUID.randomUUID()));
  }

  @Test
  void banOverridesMembershipTrustAndPublicVisibility() {
    Island i = island();
    UUID player = UUID.randomUUID();
    i.setLocked(false);
    i.getMembers().put(player, new IslandMember(player, Role.SUB_OWNER));
    i.getTrustedPlayers().add(player);
    i.getBannedPlayers().add(player);
    assertFalse(HomeService.canVisit(i, player));
    assertFalse(HomeService.canManage(i, player));
  }

  @Test
  void visitorRoleDoesNotGrantPrivateAccess() {
    Island i = island();
    UUID visitor = UUID.randomUUID();
    i.getMembers().put(visitor, new IslandMember(visitor, Role.VISITOR));
    assertFalse(HomeService.canVisit(i, visitor));
  }
}
