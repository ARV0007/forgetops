package com.forgetops.company;

import com.forgetops.company.CompanyConnectors.MarketingConnector;
import com.forgetops.company.CompanyModel.MarketingContact;
import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageService;
import com.forgetops.subject.SubjectService;
import com.forgetops.testsupport.AiFakes.FakeCompanyRepository;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Day 10: remember the "no", forget the person. */
class MarketingServiceTest {

    private static final String PEPPER = "test-pepper-0123456789";
    private FakeCompanyRepository repo;
    private ForgetOpsClient forgetOps;
    private MarketingService marketing;

    @BeforeEach
    void setUp() {
        FakeSubjectRepository subjects = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        LineageService lineage = new LineageService(new FakePassportRepository(stores), stores, subjects);
        SubjectService subjectService = new SubjectService(subjects, new InMemoryKeyVault(), lineage);
        forgetOps = new InProcessForgetOpsClient(subjects, subjectService, lineage);
        repo = new FakeCompanyRepository();
        marketing = new MarketingService(repo, forgetOps, PEPPER);
    }

    @Test
    void deletingAContactSuppressesItFirstAndKeepsOnlyAKeyedFingerprint() {
        MarketingContact priya = marketing.enrol("cust-priya", "WhatsApp", "+91 98765 43210", "festive-offers");
        marketing.enrol("cust-rahul", "whatsapp", "+91 90000 11111", "festive-offers");
        MarketingConnector connector = new MarketingConnector(repo, marketing);

        assertThat(connector.delete(List.of("contact:" + priya.id()))).isEqualTo(1);
        assertThat(connector.delete(List.of("contact:" + priya.id()))).isZero();      // idempotent

        assertThat(repo.contacts).extracting(MarketingContact::customerRef).containsExactly("cust-rahul");
        assertThat(repo.suppressed).hasSize(1);
        String fingerprint = repo.suppressed.keySet().iterator().next();
        assertThat(fingerprint).hasSize(64).doesNotContain("98765");
        assertThat(marketing.recipients("festive-offers")).extracting(MarketingContact::customerRef)
                .containsExactly("cust-rahul");
    }

    @Test
    void anOptedOutContactCannotBeReEnrolledInAnyFormatting() {
        MarketingContact priya = marketing.enrol("cust-priya", "whatsapp", "+91 98765 43210", "festive-offers");
        marketing.suppress(priya);

        for (String sameNumber : List.of("+91 98765 43210", "+91-98765-43210", "+91 (98765) 43210", "+919876543210")) {
            assertThatThrownBy(() -> marketing.enrol("anyone", "whatsapp", sameNumber, "new-year"))
                    .as(sameNumber).isInstanceOf(MarketingService.Suppressed.class);
        }
        // Another channel is another consent: the email address was never suppressed.
        assertThat(marketing.enrol("cust-priya", "email", "priya.s@example.com", "new-year")).isNotNull();
    }

    @Test
    void withoutThePepperTheFingerprintCannotBeRecomputed() {
        MarketingService otherPepper = new MarketingService(repo, forgetOps, "a-different-pepper-xyz");
        assertThat(marketing.fingerprint("whatsapp", "+91 98765 43210"))
                .isEqualTo(marketing.fingerprint("whatsapp", "+919876543210"))
                .isNotEqualTo(otherPepper.fingerprint("whatsapp", "+91 98765 43210"));
        assertThatThrownBy(() -> new MarketingService(repo, forgetOps, "short"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void badContactsAreRefused() {
        assertThatThrownBy(() -> marketing.enrol("cust-priya", "pigeon", "roof", "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> marketing.enrol("cust-priya", "sms", " ", "x"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
