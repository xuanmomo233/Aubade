# Aubade 空岛家园

Aubade 是运行于 **Java 21 和 Paper** 的独立空岛家园插件。每位玩家可创建一个空岛。玩家进入时，插件将空岛放入世界池的空闲槽位。整个池世界无人达到回收时间后，插件卸载世界并按空岛 UUID 归档。

- 使用 Aubade 的 YAML / JSON 蓝图开局。安装 WorldEdit 后也可选用 `.schem`。
- 支持成员、协管、邀请、封禁、公开参观、出生点和传送点。
- SQLite 或 MySQL 由 Aubade 自己管理。ArcartX 提供玩家面板，基础操作也可通过命令完成。付费扩建使用 Vault 经济服务。

编译时将 ArcartX 2.10.100 和 Vault API 放在 `aubade-core/libs/ArcartX-2.10.100.jar` 与 `aubade-core/libs/Vault.jar`。执行 `./gradlew :aubade-core:build`，将 `aubade-core/build/libs/` 内 Aubade JAR 放入服务器 `plugins/`。

GitHub Actions 通过 `AUBADE_ARCARTX_JAR_URL` 和 `AUBADE_VAULT_JAR_URL` 获取这两个编译依赖。请在仓库 Secrets 中配置构建环境可访问的 HTTPS 地址。

```text
/aubade create default
/aubade home
/aubade gui
/aubade list
/aubade upgrade
```

独立版从 `plugins/Aubade` 读取配置，用单服世界池验证创建、进出、保护和归档。其他插件可从 Bukkit 服务注册表获取 `xuanmo.aubade.api.IslandAccess`，在主线程查询已挂载岛屿的 UUID、岛主、当前世界、岛心和可用边界。炉律据此检查布置权限，按相对岛心坐标恢复布局。`:aubade-core:apiJar` 产出供其他插件编译使用的 API JAR。服务器安装同版本的 Aubade 插件 JAR。

[GPL-3.0](LICENSE)
