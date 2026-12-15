package plus.maa.backend.common.utils

import freemarker.template.Configuration
import freemarker.template.TemplateException
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import java.io.IOException
import java.io.StringWriter
import java.nio.charset.StandardCharsets
import java.util.Locale

object FreeMarkerUtils {
    private val cfg = Configuration(Configuration.VERSION_2_3_32)

    init {
        cfg.setClassForTemplateLoading(FreeMarkerUtils::class.java, "/static/templates/ftlh")
        cfg.setEncoding(Locale.CHINA, StandardCharsets.UTF_8.name())
    }

    fun parseData(templateName: String, dataModel: Any?): String {
        try {
            val template = cfg.getTemplate(templateName)
            val sw = StringWriter()
            template.process(dataModel, sw)
            return sw.toString()
        } catch (e: IOException) {
            throw MaaResultException(MaaStatusCode.TEMPLATE_LOAD_FAILED, cause = e)
        } catch (e: TemplateException) {
            throw MaaResultException(MaaStatusCode.TEMPLATE_RENDER_FAILED, cause = e)
        }
    }
}
