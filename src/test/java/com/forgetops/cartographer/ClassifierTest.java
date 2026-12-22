package com.forgetops.cartographer;

import com.forgetops.ai.ChatModel;
import com.forgetops.cartographer.CartographerModel.LocationProfile;
import com.forgetops.cartographer.Classifier.Classification;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ClassifierTest {

    private static final LocationProfile CRM = new LocationProfile("table:company_crm_export", "TABLE",
            List.of("id", "full_name", "mobile", "city", "notes"),
            List.of(Map.of("id", "1", "full_name", "Priya Sharma", "mobile", "9876543210", "city", "Indore",
                    "notes", "VIP, call in the evening")));

    private static final LocationProfile CATALOG = new LocationProfile("table:company_product_catalog", "TABLE",
            List.of("sku", "title", "price_inr"),
            List.of(Map.of("sku", "KUR-BLU-M", "title", "Blue cotton kurta (M)", "price_inr", "899")));

    @Test
    void theModelSeesMeaningAndTheRegexAddsWhatItMissed() {
        // The model names full_name/city/notes (which regex can't see), forgets mobile, and invents a column.
        Classifier classifier = new Classifier(answering("""
                {"personal": true, "personalColumns": ["full_name", "city", "notes", "aadhaar_no"],
                 "reason": "Names, cities and notes about individual customers"}"""));

        Classification c = classifier.classify(CRM);

        assertThat(c.personal()).isTrue();
        assertThat(c.personalColumns()).containsExactly("full_name", "mobile", "city", "notes"); // no made-up column
        assertThat(c.decidedBy()).isEqualTo("llm+regex");
    }

    @Test
    void aPhoneNumberIsPersonalDataWhateverTheModelSays() {
        Classifier classifier = new Classifier(answering("""
                {"personal": false, "personalColumns": [], "reason": "Looks like a marketing table"}"""));

        Classification c = classifier.classify(CRM);

        assertThat(c.personal()).isTrue();
        assertThat(c.personalColumns()).containsExactly("mobile");
        assertThat(c.decidedBy()).isEqualTo("regex (overruled the llm)");
    }

    @Test
    void aBrokenModelFallsBackToTheRegex() {
        Classifier classifier = new Classifier(broken());

        assertThat(classifier.classify(CRM).decidedBy()).isEqualTo("regex (llm unavailable)");
        assertThat(classifier.classify(CRM).personal()).isTrue();
    }

    @Test
    void aProductCatalogIsNotPersonalData() {
        Classifier classifier = new Classifier(answering("""
                {"personal": false, "personalColumns": [], "reason": "Products and prices, no people"}"""));

        Classification c = classifier.classify(CATALOG);

        assertThat(c.personal()).isFalse();
        assertThat(c.decidedBy()).isEqualTo("none");
        assertThat(c.personalColumns()).isEmpty();
    }

    private static ChatModel answering(String json) {
        return new ChatModel() {
            @Override
            public String chat(List<Message> messages) {
                return "";
            }

            @Override
            public String chatJson(List<Message> messages, Map<String, Object> jsonSchema) {
                return json;
            }

            @Override
            public String modelName() {
                return "fake";
            }
        };
    }

    private static ChatModel broken() {
        return new ChatModel() {
            @Override
            public String chat(List<Message> messages) {
                throw new IllegalStateException("Ollama is down");
            }

            @Override
            public String chatJson(List<Message> messages, Map<String, Object> jsonSchema) {
                throw new IllegalStateException("Ollama is down");
            }

            @Override
            public String modelName() {
                return "fake";
            }
        };
    }
}
