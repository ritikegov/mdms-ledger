package org.egov.mdms.ledger.api;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import org.egov.mdms.ledger.publish.PublishService;
import org.egov.mdms.ledger.records.RecordService;
import org.egov.mdms.ledger.records.RecordService.Kind;
import org.junit.jupiter.api.Test;

class RecordControllerTest {

    private final RecordService records = mock(RecordService.class);
    private final PublishService publish = mock(PublishService.class);
    private final RecordController controller = new RecordController(records, publish);

    @Test
    void missingTenantOrSchemaIsABadRequestNotADigitCall() {
        assertThatThrownBy(() -> controller.validate(new RecordController.ValidateRequest(null, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("tenantId is required");
        assertThatThrownBy(() -> controller.validate(new RecordController.ValidateRequest("dev", " ", null, null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("schemaCode is required");
        assertThatThrownBy(() -> controller.records("", "common-masters.GenderType"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("tenantId is required");
        assertThatThrownBy(() -> controller.tenants(""))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("schemaCode is required");
        assertThatThrownBy(() -> controller.history(Kind.DATA, "dev", "", "MALE"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("schemaCode is required");

        verifyNoInteractions(records, publish);
    }
}
