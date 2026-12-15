package plus.maa.backend.config.doc

import io.swagger.v3.oas.annotations.security.SecurityRequirement
import java.lang.annotation.Inherited

/** 仅声明 OpenAPI 认证要求，不执行 API Key 校验。 */
@Target(
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY_GETTER,
    AnnotationTarget.PROPERTY_SETTER,
    AnnotationTarget.CLASS,
    AnnotationTarget.ANNOTATION_CLASS,
)
@Retention(
    AnnotationRetention.RUNTIME,
)
@Inherited
@SecurityRequirement(name = SpringDocConfig.SECURITY_SCHEME_API_KEY)
annotation class RequireApiKey
