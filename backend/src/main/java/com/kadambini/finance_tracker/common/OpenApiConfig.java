package com.kadambini.finance_tracker.common;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.math.BigDecimal;

@Configuration
class OpenApiConfig {
    @Bean
    OpenAPI financeApi() {
        SpringDocUtils.getConfig().replaceWithSchema(BigDecimal.class, new StringSchema()
                .pattern("^-?[0-9]+(?:\\.[0-9]+)?$")
                .description("Decimal value serialized as a string to preserve precision."));
        return new OpenAPI()
                .info(new Info().title("Finance Tracker API").version("v1"))
                .components(new Components().addSecuritySchemes("bearerJwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearerJwt"));
    }
}
