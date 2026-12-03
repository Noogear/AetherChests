# AetherChests

适用于 Paper 与 Folia **1.21.4-26.3** 的自定义箱子插件。

## 主要功能

- **多页容器**：支持自定义箱子行数与页数，可使用箱子、陷阱箱、木桶外观及粒子效果。
- **无限存储单元**：支持单品类物品超大容量存储，兼容原版漏斗自动输入与抽取。
- **链接箱**：左键绑定已放置的箱子后，放置即可异地共享原箱的库存与功能，支持独立外观与粒子效果。
- **自动吸取**：按整区块或指定范围自动收集地面掉落物，支持物品过滤与破坏时自动进背包。
- **自动售卖**：定时出售箱内物品并汇总播报收益，支持售卖倍率与自定义价格，也可搭配外部经济或商店插件使用。
- **全息展示**：可选搭配 PacketEvents 使用，在玩家进入统一可视范围时显示箱子上方全息，支持每个箱子自定义全息样式、内容占位符与刷新周期（如存储单元物品图标/名称/数量、售卖箱近期销售额、收集箱名称标识）。
- **放置与兼容**：支持限制特殊箱子六邻格（上下前后左右）禁止紧邻放置；支持 SQLite、MySQL、MariaDB 存储；兼容主流领地与空岛保护插件，可选配合 CraftEngine（自定义外观）、RoseStacker（堆叠掉落物）和 PacketEvents（全息展示）使用。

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

- `config.yml`：数据库、任务间隔、相邻放置限制、全息统一可见范围与统计窗口、存储单元界面及链接箱设置
- `messages.yml`：插件提示消息文本
- `prices.yml`：默认物品售卖价格表
- `chests/`：箱子模板配置目录，可在其中修改或新增自定义箱子（含独立的外观、粒子与全息设置）

### 全息与模板占位符

#### 1. 全息显示文本（`chests/*.yml` → `visuals.hologram.lines` / `empty-lines` / `invalidated-lines`）

在全息行文本中同时支持 `{占位符}` 与 `<占位符>` 两种写法：

- **存储单元专属**（仅限 `STORAGE_UNIT` 及链接至存储单元的 `LINKED_CHEST`，多格 `CHEST` 容器不可使用）
  - `{item_name}`：已绑定物品名称（空存储单元时显示 `-`）
  - `{amount_exact}`：精确物品数量（带千分位分隔符；空时为 `0`）
  - `{amount_formatted}`：格式化数量（随数字缩写设置自动显示为 `K`、`M` 等简写或精确值；空时为 `0`）
  - `{max_amount}`：存储数量上限（无上限时显示 `无限制`）
- **通用容器统计**
  - `{total_items}`：容器内全部物品总件数（按数字格式化设置显示；空箱时为 `0`）
  - `{occupied_slots}`：当前非空占用的格子数（非空存储单元为 `1`，空箱为 `0`）
- **售卖统计**（配合自动售卖功能使用，统计最近滑窗时间内的售卖数据）
  - `{sales_window}`：统计窗口内的总销售额（按格式化缩写显示）
  - `{sales_exact}`：统计窗口内的精确总销售额（带小数与千分位分隔符，不缩写）
  - `{sales_items}`：统计窗口内累计售出的物品总件数
  - `{sales_window_minutes}`：当前售卖统计窗口的时长（分钟，按 `hologram.sales-window-seconds` 换算）
- **归属与链接**
  - `{owner}`：箱子主人名称（有效链接箱自动指向父箱主人名称）
  - `{placer}`：当前方块实际放置者的玩家名称
  - `{parent_owner}`：父箱主人名称（独立箱子与 `{owner}` 一致；链接箱失效时显示自身主人名称）
  - `{parent_name}`：父箱模板显示名称（独立箱子显示自身模板显示名）

#### 2. 容器界面标题（`chests/*.yml` → `visuals.title`）

- **通用分页与归属**：`{page}`（当前页码）、`{pages}`（总页数）、`{owner}`（箱子主人名称，链接箱指向父箱主人）、`{placer}`（当前方块放置者名称）
- **父箱与链接**：`{parent_name}`（父箱模板显示名称）、`{parent_owner}`（父箱主人名称），适用于链接箱与存储单元
- **存储单元专属**：`{item_name}`（已绑定物品名，空时为 `-`）、`{amount_exact}`（精确数量）、`{amount_formatted}`（格式化数量）、`{max_amount}`（存储上限）（仅限 `STORAGE_UNIT` 及链接至存储单元的 `LINKED_CHEST`，多格 `CHEST` 容器不可使用）

### 主配置与消息占位符

- **`chests/*.yml` → `visuals.gui`（仅 `STORAGE_UNIT` 存储单元 5 格界面展示物品）**
  - `{max_amount}`：存储数量上限（可用于 `empty-display-item.lore` 与 `filled-display-item.lore`）
  - `{item_name}`、`{amount_exact}`、`{amount_formatted}`：仅用于 `filled-display-item.name` 与 `filled-display-item.lore`，分别表示已绑定物品名称、精确数量与格式化数量
- **`config.yml` → `linked-chest.bound-item`（已绑定链接箱物品的 `name` / `lore`）**
  - `{parent_name}`（父箱显示名称）、`{owner}` / `{parent_owner}`（父箱主人名称）、`{world}`（父箱所在世界）、`{x}` / `{y}` / `{z}`（父箱三维坐标）
- **`config.yml` → `settings.sell-command`（控制台售卖命令回退）**
  - `{player-name}`（收益玩家名）、`{price}`（本次售出发放金额）
- **`lang/zh_CN.yml` & `lang/en_US.yml`（插件提示消息）**
  - `<prefix>`：全局消息前缀（所有消息项通用）
  - `{player}`：目标或触发操作玩家名（`invalid-player`、`chest-give-sender`）
  - `{chest}`：输入的箱子模板 ID（`invalid-chest`）
  - `{name}` / `{display}` / `{id}` / `{type}`：箱子显示名称、模板 ID 与箱子类型（放置、破坏、给予、`/ac list`、`/ac info`）
  - `{amount}`：给予数量（`chest-give-sender`、`chest-give-receiver`）或售出件数（`sell-notify-line`）
  - `{count}`：数量统计（`save-finished` 为保存变更箱子数，`list-header` 为已加载模板总数）
  - `{key}` / `{value}`：`/ac info` 详情条目中的属性名与属性值（`info-line`）
  - `{item}`：物品名称（用于 `storage-wrong-item` 与 `sell-notify-line`，支持 `<lang:{item}>` 写法进行客户端本地化展示）
  - `{parent}` / `{world}` / `{x}` / `{y}` / `{z}`：绑定提示中父箱的显示名称与所在坐标（`linked-chest-bound`）
  - `{owner}`：链接箱归属校验失败时提示的父箱主人名称（`linked-chest-not-owner`）
  - `{price}` / `{total}`：自动售卖周期汇报中的单项收益（`sell-notify-line`）与本周期总收益（`sell-notify-footer`）

## 构建

```bash
./gradlew :aether-plugin:shadowJar
```

构建产物位于 `aether-plugin/build/libs/AetherChests-<version>.jar`。
