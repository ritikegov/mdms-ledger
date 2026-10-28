package org.egov.mdms.ledger.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.egov.mdms.ledger.mdms.MdmsClient;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class RecordValidatorTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final MdmsClient mdms = mock(MdmsClient.class);
    private final RecordValidator validator = new RecordValidator(mdms);

    private static final JsonNode SCHEMA = node("""
            {"type":"object","required":["code","group"],"x-unique":["code","group"],
             "x-ref-schema":[{"fieldPath":"productVariantId","schemaCode":"HCM.Products"}],
             "properties":{"code":{"type":"string"},"group":{"type":"string"},"validMaxAge":{"type":"integer"},
                           "productVariantId":{"type":"string"}}}""");

    @Test
    void reportsEverySchemaViolationWithItsLocation() {
        RecordValidator.Result r = validator.validate(SCHEMA, "dev", node("{\"code\":\"A\",\"validMaxAge\":\"old\",\"productVariantId\":\"P1\"}"), null);

        assertThat(r.valid()).isFalse();
        assertThat(r.problems()).extracting(RecordValidator.Problem::keyword).contains("required", "type");
        assertThat(r.problems()).extracting(RecordValidator.Problem::pointer).contains("#/validMaxAge");
    }

    @Test
    void buildsTheCompositeUniqueIdentifierLikeMdms() {
        when(mdms.countExisting(eq("dev"), eq("HCM.Products"), anyList())).thenReturn(1);

        RecordValidator.Result r = validator.validate(SCHEMA, "dev", node("{\"code\":\"A\",\"group\":\"MALARIA\",\"productVariantId\":\"P1\"}"), null);

        assertThat(r.valid()).isTrue();
        assertThat(r.uniqueIdentifier()).isEqualTo("A.MALARIA");
    }

    @Test
    void refusesChangingUniqueFieldsOnUpdate() {
        when(mdms.countExisting(eq("dev"), eq("HCM.Products"), anyList())).thenReturn(1);

        RecordValidator.Result r = validator.validate(SCHEMA, "dev", node("{\"code\":\"B\",\"group\":\"MALARIA\",\"productVariantId\":\"P1\"}"), "A.MALARIA");

        assertThat(r.problems()).singleElement().satisfies(p -> assertThat(p.message()).contains("cannot be changed"));
    }

    @Test
    void referencesFallBackToParentTenantsAndFailWhenMissingEverywhere() {
        when(mdms.countExisting(eq("dev.city"), eq("HCM.Products"), anyList())).thenReturn(0);
        when(mdms.countExisting(eq("dev"), eq("HCM.Products"), eq(List.of("P1")))).thenReturn(1);
        assertThat(validator.validate(SCHEMA, "dev.city", node("{\"code\":\"A\",\"group\":\"G\",\"productVariantId\":\"P1\"}"), null).valid()).isTrue();

        RecordValidator.Result missing = validator.validate(SCHEMA, "dev.city", node("{\"code\":\"A\",\"group\":\"G\",\"productVariantId\":\"P9\"}"), null);
        assertThat(missing.problems()).singleElement().satisfies(p -> assertThat(p.keyword()).isEqualTo("x-ref-schema"));
    }

    @Test
    void fallbackChainMatchesMdms() {
        assertThat(RecordValidator.fallbackChain("pb.amritsar.ward1")).containsExactly("pb.amritsar.ward1", "pb.amritsar", "pb");
    }

    private static JsonNode node(String json) {
        try {
            return JSON.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }
}
