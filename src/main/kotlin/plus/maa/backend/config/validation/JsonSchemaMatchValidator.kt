package plus.maa.backend.config.validation

import com.networknt.schema.InputFormat
import com.networknt.schema.Schema
import com.networknt.schema.SchemaLocation
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import tools.jackson.core.JacksonException

class JsonSchemaMatchValidator : ConstraintValidator<JsonSchemaMatch, String> {
    private lateinit var schema: String
    override fun initialize(constraintAnnotation: JsonSchemaMatch) {
        super.initialize(constraintAnnotation)
        schema = constraintAnnotation.schema
    }

    override fun isValid(text: String?, ctx: ConstraintValidatorContext): Boolean {
        if (text == null) return true
        val validator = validators[schema] ?: return false
        // Schema 校验器只报告 Invalid input，具体行列号在 Jackson 异常中。
        val assertions = try {
            validator.validate(text, InputFormat.JSON)
        } catch (e: Exception) {
            ctx.disableDefaultConstraintViolation()
            ctx.buildConstraintViolationWithTemplate("作业内容不是合法的 JSON: ${friendlyParseError(e)}")
                .addConstraintViolation()
            return false
        }
        if (assertions.isEmpty()) {
            return true
        } else {
            ctx.disableDefaultConstraintViolation()
            ctx.buildConstraintViolationWithTemplate(assertions.joinToString("\n") { it.message })
                .addConstraintViolation()
            return false
        }
    }

    companion object {
        const val COPILOT_SCHEMA_JSON = "static/templates/maa-copilot-schema.json"
        const val COPILOT_VIDEO_SCHEMA_JSON = "static/templates/maa-copilot-video-schema.json"
        val validators = mapOf(
            loadSchema(COPILOT_SCHEMA_JSON),
            loadSchema(COPILOT_VIDEO_SCHEMA_JSON),
        )

        @Suppress("SameParameterValue")
        private fun loadSchema(path: String): Pair<String, Schema> {
            val registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
            val schema = registry.getSchema(SchemaLocation.of("classpath:$path"))
            return path to schema
        }

        private fun friendlyParseError(e: Throwable): String {
            var cur: Throwable? = e
            while (cur != null) {
                if (cur is JacksonException) {
                    val reason = cur.originalMessage?.trim()?.takeIf { it.isNotEmpty() }
                        ?: cur.message ?: "无法解析"
                    val loc = cur.location
                    return if (loc != null) "第 ${loc.lineNr} 行 第 ${loc.columnNr} 列: $reason" else reason
                }
                cur = cur.cause
            }
            return e.message ?: "无法解析"
        }
    }
}
