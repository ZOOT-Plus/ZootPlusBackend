package plus.maa.backend.config.validation

import jakarta.validation.Validation
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator

internal fun validatorFactory() = Validation.byDefaultProvider().configure()
    .messageInterpolator(ParameterMessageInterpolator()).buildValidatorFactory()
