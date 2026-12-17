package com.namiagent.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class JsonTest {
    @Test
    void requiredStringRejectsMissingNonStringAndEmptyButPreservesWhitespace() {
        for (String input : List.of("{}", "{\"task\":null}", "{\"task\":1}", "{\"task\":\"\"}")) {
            assertThatThrownBy(() -> Json.requireNonEmptyString(Json.parseObject(input), "task"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("缺少字符串参数 'task'");
        }
        var args = Json.mapper().createObjectNode();
        for (String value : List.of(" ", "  保留换行\n")) {
            assertThat(Json.requireNonEmptyString(args.put("task", value), "task")).isEqualTo(value);
        }
    }
}
