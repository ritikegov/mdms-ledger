package org.egov.mdms.ledger.records;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.egov.mdms.ledger.audit.AuditClient;
import org.egov.mdms.ledger.config.LedgerProperties;
import org.egov.mdms.ledger.mdms.MdmsClient;
import org.egov.mdms.ledger.mdms.MdmsException;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

class RecordServiceTest {

    @Test
    void tenantsAreStillListedWhenTheRoleMayNotCount() throws Exception {
        MdmsClient mdms = mock(MdmsClient.class);
        when(mdms.objectMapper()).thenReturn(new ObjectMapper());
        when(mdms.searchSchema("tenant.tenants")).thenReturn(new ObjectMapper().readTree("{}"));
        when(mdms.searchData("pb", "tenant.tenants")).thenReturn(List.of(
                new ObjectMapper().readTree("{\"data\":{\"code\":\"pb.a\"}}"),
                new ObjectMapper().readTree("{\"data\":{\"code\":\"pb.b\"}}")));
        when(mdms.hasOwnRows(anyString(), anyString())).thenReturn(true);
        when(mdms.count(anyString(), anyString())).thenThrow(new MdmsException("/v2/_count", 401, "not authorized"));
        RecordService service = new RecordService(mdms, mock(AuditClient.class),
                new LedgerProperties("https://x.digit.org", new LedgerProperties.Mdms("/mdms-v2", "pb", 10), "/audit-service"), 100);

        assertThat(service.recordsByTenant("HCM.Types")).containsExactly(
                java.util.Map.entry("pb", -1L), java.util.Map.entry("pb.a", -1L), java.util.Map.entry("pb.b", -1L));
        verify(mdms, times(1)).count(anyString(), anyString());
    }
}
