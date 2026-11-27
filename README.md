# AetherChests

适用于 Paper 与 Folia **1.21.4-26.3** 的自定义箱子插件。

## 主要功能

- **多页容器**：支持自定义箱子行数与页数，可使用箱子、陷阱箱、木桶外观及粒子效果。
- **无限存储单元**：支持单品类物品超大容量存储，兼容原版漏斗自动输入与抽取。
- **链接箱**：左键绑定已放置的箱子后，放置即可异地共享原箱的库存与功能，支持独立外观与粒子效果。
- **自动吸取**：按整区块或指定范围自动收集地面掉落物，支持物品过滤与破坏时自动进背包。
- **自动售卖**：定时出售箱内物品并汇总播报收益，支持售卖倍率与自定义价格，也可搭配外部经济或商店插件使用。
- **数据与插件兼容**：支持 SQLite、MySQL、MariaDB 存储；兼容主流领地与空岛保护插件，可选配合 CraftEngine（自定义外观）和 RoseStacker（堆叠掉落物）使用。

## 命令与权限

主命令为 `/aetherchests`，别名 `/ac`。

| 命令 | 说明 | 权限 |
| :--- | :--- | :--- |
| `/ac give <玩家> <模板> [数量]` | 给予玩家指定箱子 | `aetherchests.give` |
| `/ac list` | 查看已加载的箱子模板 | `aetherchests.list` |
| `/ac info <模板>` | 查看模板详情 | `aetherchests.info` |
| `/ac save` | 手动保存箱子数据 | `aetherchests.save` |
| `/ac reload` | 重载配置与箱子模板 | `aetherchests.reload` |

其他权限：`aetherchests.admin`（全部管理命令，默认 `op`）、`aetherchests.bypass.owner`（绕过链接箱主人校验）、`aetherchests.bypass.protection`（绕过领地与空岛保护）。

## 配置文件

首次启动后会在 `plugins/AetherChests/` 生成以下文件：

- `config.yml`：数据库、任务间隔、存储单元界面及链接箱设置
- `messages.yml`：插件提示消息文本
- `prices.yml`：默认物品售卖价格表
- `chests/`：箱子模板配置目录，可在其中修改或新增自定义箱子

## 构建

```bash
./gradlew :aether-plugin:shadowJar
```

构建产物位于 `aether-plugin/build/libs/AetherChests-<version>.jar`。
