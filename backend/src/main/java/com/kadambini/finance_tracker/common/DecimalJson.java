package com.kadambini.finance_tracker.common;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.std.StdSerializer;

import java.math.BigDecimal;

@Configuration
class DecimalJson {
    @Bean
    JsonMapperBuilderCustomizer exactDecimalResponses() {
        var module = new SimpleModule("exact-decimal-responses");
        module.addSerializer(BigDecimal.class, new StdSerializer<BigDecimal>(BigDecimal.class) {
            @Override
            public void serialize(BigDecimal value, JsonGenerator output, SerializationContext context) {
                output.writeString(value.toPlainString());
            }
        });
        return builder -> builder.addModule(module);
    }
}
