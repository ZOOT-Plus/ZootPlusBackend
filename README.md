# ZootPlusBackend

ZOOT Plus 后端，使用 Kotlin 2.5 和 Ktor。开发需要 JDK 25，构建使用仓库自带的 Gradle Wrapper。

## 本地运行

1. 准备一个空的 PostgreSQL 18 数据库和 Valkey 或 Redis，可参考[开发环境配置](dev-docker/docker-compose.yml)。首次启动时 Flyway 会自动建表。
2. 在项目根目录新建 `application-local.conf`，填写以下三项。其他设置沿用[默认配置](src/main/resources/application.conf)，不要提交本地密钥。

   ```hocon
   database.jdbcUrl = "jdbc:postgresql://localhost:5432/zoot"
   database.password = "本地数据库密码"
   zoot.jwt.secret = "替换为至少 32 字节的本地随机密钥"
   ```

3. 运行 `./gradlew run`，打开 [Scalar](http://127.0.0.1:8848/scalar) 调试接口。Windows 下用 `gradlew.bat` 替代 `./gradlew`。

## 提交 PR 前

```sh
./gradlew ktlintFormat
./gradlew test ktlintCheck
```

测试使用嵌入式 PostgreSQL，无需启动本地服务。修改接口时可运行 `./gradlew generateSpec` 检查生成的 `build/docs/swagger.json`。

数据库结构变更请在[迁移目录](src/main/resources/db/migration/)追加 `V{n}__描述.sql`，不要修改已发布的迁移。
