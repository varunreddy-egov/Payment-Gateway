import org.egov.pg.models.TaxAndPayment;
import org.egov.pg.models.Transaction;
import org.egov.pg.models.User;
import org.egov.pg.service.gateways.paytm.PaytmGateway;
import org.egov.pg.utils.Utils;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.net.URI;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class Test {

    @Test
    void formatAmtAsRupee_whenWholeNumber_returnsTwoDecimals() {
        assertThat(Utils.formatAmtAsRupee("100")).isEqualTo("100.00");
    }

    @Test
    void formatAmtAsPaise_whenRupeeProvided_returnsPaise() {
        assertThat(Utils.formatAmtAsPaise("100.25")).isEqualTo("10025");
    }

    @Test
    void convertPaiseToRupee_whenPaiseProvided_returnsRupee() {
        assertThat(Utils.convertPaiseToRupee("1234")).isEqualTo("12.34");
    }

    @Test
    void paytmGateway_generateRedirectUri_containsExpectedQueryParams() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("paytm.active", "true")
                .withProperty("paytm.merchant.id", "MID123")
                .withProperty("paytm.merchant.secret.key", "SECRET123")
                .withProperty("paytm.merchant.industry.type", "Retail")
                .withProperty("paytm.merchant.channel.id", "WEB")
                .withProperty("paytm.merchant.website", "DEFAULT")
                .withProperty("paytm.url.debit", "https://securegw.paytm.in/order/process")
                .withProperty("paytm.url.status", "https://securegw.paytm.in/order/status");

        PaytmGateway gateway = new PaytmGateway(mock(RestTemplate.class), env);

        Transaction txn = Transaction.builder()
                .tenantId("pb")
                .txnAmount("100")
                .billId("BILL-1")
                .module("PT")
                .consumerCode("PT-1")
                .taxAndPayments(Collections.singletonList(TaxAndPayment.builder()
                        .billId("BILL-1")
                        .amountPaid(new BigDecimal("100"))
                        .taxAmount(new BigDecimal("100"))
                        .build()))
                .productInfo("Property Tax")
                .gateway("PAYTM")
                .callbackUrl("https://callback.example.com")
                .txnId("TXN-999")
                .user(User.builder().userName("usr1").mobileNumber("9999999999").emailId("a@b.com").name("U").tenantId("pb").build())
                .build();

        URI uri = gateway.generateRedirectURI(txn);

        assertThat(uri.toString()).contains("ORDER_ID=TXN-999");
        assertThat(uri.toString()).contains("TXN_AMOUNT=100.00");
        assertThat(uri.toString()).contains("CHECKSUMHASH=");
        assertThat(gateway.gatewayName()).isEqualTo("PAYTM");
        assertThat(gateway.transactionIdKeyInResponse()).isEqualTo("ORDERID");
        assertThat(gateway.isActive()).isTrue();
    }
}
