# 空岛家园

使用 `/aubade create default` 创建默认空岛。无参数的 `create` 会打开蓝图选择界面，或在界面不可用时创建默认空岛。空岛初始为私密，每个玩家可拥有一个空岛。

把 YAML / JSON 蓝图放到 `plugins/Aubade/blueprints/`。WorldEdit 启用后，可把 `.schem` 放到 `templates/`，然后用 `create schem:模板名称` 创建。蓝图或模板的建筑必须落在初始可用范围内，且留有安全的站立点。

| 命令（前缀为 `/aubade`） | 用途 |
|---|---|
| `home` / `sethome` | 回到自己的空岛，或把脚下设为出生点 |
| `gui` / `list [页]` | 打开管理面板，或浏览公开空岛 |
| `visit <玩家或 UUID>` / `leave` | 参观空岛，或离开当前参观 |
| `public` / `private` | 开放参观或设为私密 |
| `invite <在线玩家>` / `accept` / `deny` | 发送及处理 30 秒内的共建邀请 |
| `members [页]` / `role <玩家或 UUID> <member\|operator>` | 查看成员或调整协管 |
| `kick` / `ban` / `unban <玩家或 UUID>` | 移除成员、封禁或解封 |
| `upgrade` | 购买下一档扩建 |
| `setwarp` / `warp` / `delwarp` | 设置、进入或删除岛内传送点 |
| `admin pool` / `admin pool unload <序号>` | 查看池状态或归档无人的池世界 |

基础命令使用 `aubade.player` 权限，创建还需要 `aubade.player.create`，部分管理命令有独立权限。成员可以建造。协管可以邀请普通成员、处理封禁及修改公开状态。岛主可以扩建和调整协管。公开参观仍受封禁限制。

## 世界池配置

```yaml
world:
  pool:
    world-prefix: aubade_island_
    islands-per-world: 16
    slot-size: 1024
    simulation-distance: 10
    max-worlds: 16
    unload-delay-seconds: 300
    sweep-interval-seconds: 20
island:
  currency: money
  create-price: 0
  tiers:
    - {level: 0, name: 初始空岛, radius: 96, upgrade-price: 0}
    - {level: 1, name: 中型空岛, radius: 192, upgrade-price: 5000}
    - {level: 2, name: 大型空岛, radius: 336, upgrade-price: 20000}
  teleport:
    warmup-seconds: 3
    cooldown-seconds: 60
    interrupt-on-move: true
    interrupt-on-damage: true
```

`islands-per-world` 必须为完全平方数，`slot-size` 必须按 512 格对齐。最大扩建半径须满足 `slot-size / 2 - simulation-distance * 16`。扩建只调整可用边界。整个池世界无人达到 `unload-delay-seconds` 时，插件才会卸载并归档。

`/aubade admin reload` 可重载费用、档位与传送参数。世界池布局及存储变更通过重启服务器应用。已有池数据后，前缀及槽位几何须保持一致。

## 单服存档与经济

独立版使用单服世界池和自有 SQLite 或 MySQL 数据库。开启付费创建或扩建时，配置 Vault 可用的经济提供者，并将 `island.currency` 设为 `money`。

备份插件数据时，一并保留数据库、`homes/`、`pool-state.json` 和仍在运行或等待恢复的池世界目录。空岛换槽时，归档中的区块、方块实体、实体及 POI 坐标随槽位平移，出生点和传送点使用岛内相对坐标。若卸载被阻止或文件校验失败，原世界目录会保留供恢复。
