package com.forgetops.ai;

import com.forgetops.ai.AiConfig.AiProperties;
import com.forgetops.company.CustomerHistoryAssistant;
import com.forgetops.company.SummaryService;
import com.forgetops.company.SupportAgent;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The shop may run on another AI model than ForgetOps. Then ForgetOps must go on judging with its own. */
class ShopModelTest {

    private final AiConfig config = new AiConfig();

    @Test
    void theShopUsesItsOwnModelAndForgetOpsKeepsIts() {
        AiProperties props = new AiProperties("http://localhost:1", "ours", "theirs", "embed", 1);
        assertThat(config.shopChatModel(props).modelName()).isEqualTo("theirs");
        assertThat(config.ollamaClient(props).modelName()).isEqualTo("ours");
    }

    @Test
    void withoutASettingBothUseTheSame() {
        assertThat(config.shopChatModel(new AiProperties("http://localhost:1", "ours", "", "embed", 1)).modelName()).isEqualTo("ours");
        assertThat(config.shopChatModel(new AiProperties("http://localhost:1", "ours", null, "embed", 1)).modelName()).isEqualTo("ours");
    }

    @Test
    void everyPartOfTheShopAsksTheShopsModel() {
        for (Class<?> part : List.of(SupportAgent.class, SummaryService.class, CustomerHistoryAssistant.class)) {
            assertThat(Arrays.stream(part.getConstructors()).flatMap(c -> Arrays.stream(c.getParameters()))
                    .filter(p -> p.getType() == ChatModel.class))
                    .as(part.getSimpleName()).isNotEmpty()
                    .allSatisfy(p -> assertThat(p.getAnnotation(Qualifier.class).value()).isEqualTo("shopChatModel"));
        }
    }
}
