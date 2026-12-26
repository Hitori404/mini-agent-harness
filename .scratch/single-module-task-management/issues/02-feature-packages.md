# 02: 按功能合包

**What to build:** 开发者按功能找到接口与实现，在同一个应用中既能直接测试 Agent，也能通过 HTTP 使用它。新的 Java 包名取代原有的 core 和 example 包前缀。

**Blocked by:** 01 统一构建

**Status:** done

- [x] 启动类和配置类位于 com.xq.miniagent 根包。agent、model、session、tool、mcp、controller 六个功能包分别承载执行、模型、会话、工具、远端协议和 HTTP 入口。
- [x] ChatModel 与模型客户端同属 model，SessionStore 与 JDBC 实现同属 session。RunResourceProvider、RunResources、Tool 及工具实现归入 tool，McpTool 能继续使用包内的参数解析能力。
- [x] 迁移生产和测试代码的导入，旧包不再有调用方。更新使用说明、源码链接和 Java 迁移示例，说明独立核心 JAR 已停止交付。
- [x] 直接构造 ReActAgent 的测试无需 Spring、数据库和真实模型。执行循环仍通过接口使用模型、会话存储和工具，不负责协议转换或 SQL。
- [x] 验证启动类默认扫描能装配全部组件。按统一构建时的回归范围核对问答、会话隔离、工具配对、文件读写和 MCP，记录实际结果。
