package plus.maa.backend.repository

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 若默认值为 now()，迁移时所有旧关卡都会进入 lite 窗口。 */
class ArkLevelUpdatedAtMigrationTest : TestDbSupport() {
    @Test
    fun updatedAtColumnAcceptsNullAndHasNoDefault() {
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute(
                    "INSERT INTO ark_level (level_id, stage_id, sha, width, height, updated_at) " +
                        "VALUES ('lv-null', 'st-null', 'sha-null', 1, 1, NULL)",
                )
                stmt.execute(
                    "INSERT INTO ark_level (level_id, stage_id, sha, width, height) " +
                        "VALUES ('lv-default', 'st-default', 'sha-default', 1, 1)",
                )

                stmt.executeQuery(
                    "SELECT is_nullable, column_default FROM information_schema.columns " +
                        "WHERE table_name = 'ark_level' AND column_name = 'updated_at'",
                ).use { rs ->
                    assertTrue(rs.next(), "updated_at 列应存在于 ark_level")
                    assertEquals("YES", rs.getString("is_nullable"), "必须是可空列（存量行未回填时为 NULL）")
                    assertEquals(null, rs.getString("column_default"), "不得有默认值（DEFAULT now() 会制造 3 个月平台期）")
                }

                stmt.executeQuery(
                    "SELECT updated_at FROM ark_level WHERE level_id IN ('lv-null', 'lv-default') ORDER BY level_id",
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals(null, rs.getTimestamp("updated_at"), "不指定该列时不应自动填值")
                    assertTrue(rs.next())
                    assertEquals(null, rs.getTimestamp("updated_at"), "显式 NULL 必须能落库")
                }
            }
        }
    }

    @Test
    fun liteIndexExists() {
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT indexdef FROM pg_indexes WHERE tablename = 'ark_level' " +
                        "AND indexname = 'idx_ark_level_cat_one_updated_at'",
                ).use { rs ->
                    assertNotNull(rs.next(), "联合索引应存在")
                    assertTrue(
                        rs.getString("indexdef").contains("(cat_one, updated_at)"),
                        "索引列顺序应为 (cat_one, updated_at)，实际 ${rs.getString("indexdef")}",
                    )
                }
            }
        }
    }
}
