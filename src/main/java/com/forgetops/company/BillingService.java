package com.forgetops.company;

import com.forgetops.company.CompanyModel.Invoice;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static com.forgetops.company.CompanyModel.STORE_INVOICES;

/**
 * The shop's invoices. Purpose "billing", which is NOT based on consent: tax law requires them,
 * so a request to be forgotten can't remove them early (Counsel retains them, Day 10).
 */
@Service
public class BillingService {

    static final String PURPOSE = "billing";

    private final CompanyRepository repo;
    private final ForgetOpsClient forgetOps;

    public BillingService(CompanyRepository repo, ForgetOpsClient forgetOps) {
        this.repo = repo;
        this.forgetOps = forgetOps;
    }

    /** The amount is in paise and must be positive; the server, not the client, decides the issue date. */
    public Invoice issue(String customerRef, String orderRef, String billingName, long amountPaise) {
        if (amountPaise <= 0) {
            throw new IllegalArgumentException("An invoice amount must be positive");
        }
        if (customerRef == null || customerRef.isBlank() || orderRef == null || orderRef.isBlank()
                || billingName == null || billingName.isBlank()) {
            throw new IllegalArgumentException("An invoice needs a customer, an order and a billing name");
        }
        UUID id = UUID.randomUUID();
        UUID subject = forgetOps.ensureSubject(customerRef);
        UUID passport = forgetOps.registerOriginal(subject, STORE_INVOICES, "invoice:" + id, PURPOSE);
        Invoice invoice = new Invoice(id, customerRef, orderRef, billingName, amountPaise, LocalDate.now(),
                List.of(passport), null);
        repo.insertInvoice(invoice);
        return invoice;
    }
}
