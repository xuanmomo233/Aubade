# API 概览

`aubade-core` 提供家园服务、动态世界池、归档、权限和界面。模块通过宿主的 `axs-api` 注册 `IslandQueryable` 与 `IslandPermissionCheckable` 能力。

空岛由 UUID 标识。归档状态下可以查询名称、所有者和成员。世界与绝对坐标只用于当前停放状态，跨模块调用方不应把它当作持久地址。

`aubade-game-skyblock` 提供唯一的空岛玩法标识和基础命令。池世界由核心服务按需管理。
