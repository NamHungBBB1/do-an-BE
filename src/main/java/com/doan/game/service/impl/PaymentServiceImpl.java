package com.doan.game.service.impl;

import com.doan.game.DTO.request.BuyAddonRequest;
import com.doan.game.DTO.request.BuyPlanRequest;
import com.doan.game.DTO.response.PageResponse;
import com.doan.game.DTO.response.PaymentResponse;
import com.doan.game.DTO.response.PaymentStatusResponse;
import com.doan.game.DTO.response.TransactionAdminResponse;
import com.doan.game.DTO.response.TransactionDetailResponse;
import com.doan.game.DTO.response.TransactionStatsResponse;
import com.doan.game.configuration.ClockConfig;
import com.doan.game.configuration.PayOsProperties;
import com.doan.game.entity.Account;
import com.doan.game.entity.Entitlement;
import com.doan.game.entity.Plan;
import com.doan.game.entity.SlotAddon;
import com.doan.game.entity.SlotAddonPrice;
import com.doan.game.entity.Transaction;
import com.doan.game.enums.EntitlementSource;
import com.doan.game.enums.PlanKind;
import com.doan.game.enums.TransactionPurpose;
import com.doan.game.enums.TransactionStatus;
import com.doan.game.exception.AppException;
import com.doan.game.exception.ErrorCode;
import com.doan.game.repository.AccountRepository;
import com.doan.game.repository.EntitlementRepository;
import com.doan.game.repository.PlanRepository;
import com.doan.game.repository.SlotAddonPriceRepository;
import com.doan.game.repository.SlotAddonRepository;
import com.doan.game.repository.TransactionRepository;
import com.doan.game.service.EntitlementFactory;
import com.doan.game.service.OutgoingMail;
import com.doan.game.service.PaymentService;
import com.doan.game.service.SlotQuotaService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.payos.PayOS;
import vn.payos.exception.PayOSException;
import vn.payos.model.v2.paymentRequests.CreatePaymentLinkRequest;
import vn.payos.model.v2.paymentRequests.CreatePaymentLinkResponse;
import vn.payos.model.v2.paymentRequests.PaymentLink;
import vn.payos.model.webhooks.WebhookData;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.time.Duration;
import com.doan.game.enums.Role;
import com.doan.game.repository.AccountRoleRepository;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Ruột thật đầu tiên của BE (02/10). Ba quy tắc giữ cho đúng:
 *  1. Trạng thái giao dịch chỉ đi tới: PENDING -> PAID hoặc PENDING -> FAILED, không bao giờ lùi.
 *  2. Ghi nhận PAID là idempotent: webhook về hai lần, hay webhook và GET trạng thái (FE poll) cùng lúc,
 *     chỉ cấp gói một lần (khoá hàng + Entitlement.transactionId UNIQUE).
 *  3. Ngày gói tính theo giờ Việt Nam qua Clock; gia hạn nối tiếp từ ngày sau hạn cũ.
 *  4. Tiền đã về thì không bao giờ chỉ nằm trong log (P-01, 10/10): lệch tiền → đơn đánh dấu needsReview + note
 *     cho admin đối soát; trả sau khi đơn đã FAILED (huỷ / hết hạn) → vẫn cấp gói, ghi note (Hưng chốt 09/10 "tự cấp gói").
 */
@Service
@RequiredArgsConstructor
public class PaymentServiceImpl implements PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentServiceImpl.class);
    private static final DateTimeFormatter PAYOS_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    public static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter DMY_HM = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");
    /** Link / QR PayOS sống 24 h; cron đối soát mọi đơn PENDING đã quá SWEEP_MIN_AGE (đủ để webhook kịp về). */
    static final Duration LINK_TTL = Duration.ofHours(24);
    static final Duration REUSE_MARGIN = Duration.ofMinutes(1);
    static final Duration SWEEP_MIN_AGE = Duration.ofMinutes(2);

    private final TransactionRepository transactionRepo;
    private final EntitlementRepository entitlementRepo;
    /** Quy tắc ngày của gói sống ở đó, dùng chung cho admin cấp tay. */
    private final EntitlementFactory entitlementFactory;
    private final AccountRepository accountRepo;
    private final PlanRepository planRepo;
    /** Ví slot: cộng base của gói + add-on để in "tổng ví sau khi cộng" trong biên nhận pack. */
    private final SlotAddonRepository addonRepo;
    private final SlotAddonPriceRepository addonPriceRepo;
    /** Không có khoá thì không có bean (PayOsConfig); getIfAvailable() trả null thay vì chết lúc khởi động. */
    private final ObjectProvider<PayOS> payOS;
    private final PayOsProperties payOsProps;
    private final Clock clock;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher events;
    private final AccountRoleRepository accountRoleRepo;
    /** Cron đối soát mỗi đơn trong giao dịch riêng (P-06): một đơn hỏng không kéo cả lô rollback. */
    private final TransactionTemplate txTemplate;

    // ------------------------------------------------------------------ tạo link
    @Override
    @Transactional
    public PaymentResponse createPayment(UUID accountId, BuyPlanRequest req) {
        PlanKind kind = PlanServiceImpl.parseKind(req.kind());
        Account account = lockCustomer(accountId);
        // 18/11/2026 (Q16): gói gốc chỉ mua MỘT lần; đã có thì 4008 — muốn thêm chỗ thì mua pack.
        if (hasActivePlan(accountId, kind)) {
            throw new AppException(ErrorCode.PLAN_ALREADY_OWNED, planLabel(kind));
        }
        Plan plan = planRepo.findByKind(kind)
                .orElseThrow(() -> new AppException(ErrorCode.PLAN_PRICE_NOT_SET, kind.name()));
        long price = plan.getPrice();
        // Idempotent: còn đơn mua gói chờ, cùng giá, QR còn hạn ít nhất 1 phút thì trả lại đúng đơn đó.
        // Bấm Mua hai lần hay tải lại trang không sinh đơn rác, không có hai QR để lỡ trả hai lần.
        Optional<Transaction> open = transactionRepo
                .findFirstByAccount_IdAndKindAndStatusAndExpiresAtAfterOrderByCreatedAtDesc(
                        accountId, kind, TransactionStatus.PENDING, Instant.now(clock).plus(REUSE_MARGIN))
                .filter(t -> t.getPurpose() == TransactionPurpose.NEW
                        && t.getQrCode() != null && t.getAmount() == price);
        if (open.isPresent()) {
            return toPaymentResponse(open.get());
        }

        Transaction tx = new Transaction();
        tx.setAccount(account);
        tx.setOrderCode(generateOrderCode());
        tx.setKind(kind);
        // Gói vĩnh viễn: NEW mãi, không còn RENEW; months để NULL (cột chỉ đọc đơn cũ).
        tx.setPurpose(TransactionPurpose.NEW);
        tx.setAmount(price);
        tx.setStatus(TransactionStatus.PENDING);
        tx.setCreatedAt(Instant.now(clock));
        // Lưu trước khi gọi PayOS: webhook chỉ tin orderCode đã có trong bảng.
        tx = transactionRepo.saveAndFlush(tx);

        // Nội dung chuyển khoản: PayOS giới hạn ngắn, không dấu.
        return openPayOsLink(tx, "FinTeen " + (kind == PlanKind.PARENT ? "goi phu huynh" : "goi giao vien"));
    }

    /**
     * Mua gói slot thêm (18/11/2026): chỉ chủ gói gốc cùng loại (3005), {@code packs ≥ 1} và KHÔNG có
     * trần số pack — trần duy nhất là tổng tiền {@code packs × giá} ≤ MAX_PRICE_VND (1001). Giá pack
     * do admin đặt, chưa đặt → 4002. Amount chép vào đơn nên đổi giá sau không ảnh hưởng đơn cũ.
     */
    @Override
    @Transactional
    public PaymentResponse createAddonPayment(UUID accountId, BuyAddonRequest req) {
        PlanKind kind = PlanServiceImpl.parseKind(req.kind());
        Account account = lockCustomer(accountId);
        if (!hasActivePlan(accountId, kind)) {
            throw new AppException(ErrorCode.PLAN_REQUIRED, planLabel(kind));
        }
        int packs = req.packs() == null ? 0 : req.packs();
        if (packs < 1) {
            throw new AppException(ErrorCode.VALIDATION_FAILED, "packs: phải từ 1 trở lên");
        }
        long unitPrice = addonPriceRepo.findByKind(kind)
                .map(SlotAddonPrice::getPrice)
                .filter(p -> p != null && p > 0)
                .orElseThrow(() -> new AppException(ErrorCode.PLAN_PRICE_NOT_SET, "addon " + kind.name()));
        long amount = unitPrice * packs;
        if (amount > PlanServiceImpl.MAX_PRICE_VND) {
            throw new AppException(ErrorCode.VALIDATION_FAILED,
                    "packs: tổng tiền tối đa " + PlanServiceImpl.MAX_PRICE_VND + " đ");
        }
        Optional<Transaction> open = transactionRepo
                .findFirstByAccount_IdAndKindAndStatusAndExpiresAtAfterOrderByCreatedAtDesc(
                        accountId, kind, TransactionStatus.PENDING, Instant.now(clock).plus(REUSE_MARGIN))
                .filter(t -> t.getPurpose() == TransactionPurpose.ADDON && t.getQrCode() != null
                        && t.getAmount() == amount && t.getPacks() != null && t.getPacks() == packs);
        if (open.isPresent()) {
            return toPaymentResponse(open.get());
        }

        Transaction tx = new Transaction();
        tx.setAccount(account);
        tx.setOrderCode(generateOrderCode());
        tx.setKind(kind);
        tx.setPurpose(TransactionPurpose.ADDON);
        tx.setPacks(packs);
        tx.setAmount(amount);
        tx.setStatus(TransactionStatus.PENDING);
        tx.setCreatedAt(Instant.now(clock));
        tx = transactionRepo.saveAndFlush(tx);

        return openPayOsLink(tx, "FinTeen mua them slot");
    }

    /** Khoá tài khoản (P-02) và chặn vai nội bộ mua hàng (P-08, mở rộng 23/10 cho mọi vai nội bộ). */
    private Account lockCustomer(UUID accountId) {
        Account account = accountRepo.lockById(accountId)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "account " + accountId));
        if (accountRoleRepo.isInternal(accountId)) {
            throw new AppException(ErrorCode.INTERNAL_ACCOUNT_NOT_CUSTOMER);
        }
        return account;
    }

    /** Tạo QR PayOS cho một đơn đã lưu (PENDING) và ghi lại thông tin cổng trả về. */
    private PaymentResponse openPayOsLink(Transaction tx, String description) {
        PayOS client = client();
        Instant expiresAt = Instant.now(clock).plus(LINK_TTL).truncatedTo(ChronoUnit.SECONDS);
        CreatePaymentLinkRequest data = CreatePaymentLinkRequest.builder()
                .orderCode(tx.getOrderCode())
                .amount(tx.getAmount())
                .description(description)
                .returnUrl(payOsProps.returnUrl())
                .cancelUrl(payOsProps.cancelUrl())
                // Link tự hết hạn sau 24h để giao dịch treo không sống mãi; cron thấy EXPIRED thì FAILED.
                .expiredAt(expiresAt.getEpochSecond())
                .build();
        try {
            CreatePaymentLinkResponse res = client.paymentRequests().create(data);
            tx.setGatewayRef(res.getPaymentLinkId());
            tx.setQrCode(res.getQrCode());
            tx.setBankBin(res.getBin());
            tx.setBankAccountNumber(res.getAccountNumber());
            tx.setBankAccountName(res.getAccountName());
            tx.setTransferNote(res.getDescription());
            tx.setExpiresAt(expiresAt);
            return toPaymentResponse(tx);
        } catch (PayOSException e) {
            // Ném ra là rollback cả dòng PENDING: không có link thì không có giao dịch.
            throw new AppException(ErrorCode.PAYOS_ERROR, e.getMessage());
        }
    }

    // ------------------------------------------------------------------ xem / huỷ
    @Override
    @Transactional
    public PaymentStatusResponse getPayment(UUID accountId, long orderCode) {
        Transaction tx = findOwnedTransaction(accountId, orderCode);
        if (tx.getStatus() == TransactionStatus.PENDING) {
            reconcileWithPayOS(tx);
        }
        return toStatus(tx);
    }

    @Override
    @Transactional(readOnly = true)
    public List<TransactionAdminResponse> listMyTransactions(UUID accountId, int page, int size) {
        Pageable pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100));
        // GV chốt: người dùng không thấy "chờ thanh toán" — đơn PENDING chỉ phục vụ webhook/cron/admin.
        return transactionRepo.findByAccount_IdAndStatusInOrderByCreatedAtDesc(
                        accountId, List.of(TransactionStatus.PAID, TransactionStatus.FAILED), pageable)
                .map(PaymentServiceImpl::toAdmin).getContent();
    }

    @Override
    @Transactional
    public void cancelPayment(UUID accountId, long orderCode, String reason) {
        Transaction tx = findOwnedTransaction(accountId, orderCode);
        if (tx.getStatus() != TransactionStatus.PENDING) {
            throw new AppException(ErrorCode.TRANSACTION_NOT_PENDING, String.valueOf(orderCode));
        }
        try {
            client().paymentRequests().cancel(orderCode, reason == null || reason.isBlank() ? "Nguoi dung huy" : reason);
        } catch (PayOSException e) {
            throw new AppException(ErrorCode.PAYOS_ERROR, e.getMessage());
        }
        tx.setStatus(TransactionStatus.FAILED);
    }

    // ------------------------------------------------------------------ webhook
    @Override
    @Transactional
    public void handleWebhook(String body) {
        PayOS client = payOS.getIfAvailable();
        if (client == null) {
            log.warn("Webhook PayOS tới nhưng máy chủ chưa cấu hình khoá — bỏ qua");
            return;
        }
        WebhookData data;
        try {
            // Demo chính chủ truyền ObjectNode vào verify(); đọc body thô thành cây JSON rồi đưa y như vậy.
            data = client.webhooks().verify(objectMapper.readTree(body));
        } catch (Exception e) {
            log.warn("Webhook PayOS sai chữ ký hoặc body lạ — bỏ qua: {}", e.getMessage());
            return;
        }
        Optional<Transaction> opt = transactionRepo.lockByOrderCode(data.getOrderCode());
        if (opt.isEmpty()) {
            // PayOS gửi webhook thử khi đăng ký URL, orderCode không có thật. Phải nhận 200, không phải lỗi.
            log.info("Webhook PayOS orderCode {} không có trong hệ thống — bỏ qua", data.getOrderCode());
            return;
        }
        Transaction tx = opt.get();
        if (!"00".equals(data.getCode())) {
            log.info("Webhook PayOS orderCode {} báo code {} ({}) — chưa phải thanh toán thành công",
                    data.getOrderCode(), data.getCode(), data.getDesc());
            return;
        }
        // Mã giao dịch ngân hàng chỉ có SAU khi tiền về. Webhook là nguồn gốc nên ghi đè mã cũ.
        setBankReference(tx, data.getReference());
        if (!Objects.equals(data.getAmount(), tx.getAmount())) {
            // Tiền đã về nhưng lệch: không cấp gói, nhưng cũng không để chuyện này chỉ nằm trong log (P-01).
            // Đơn vẫn PENDING, đánh dấu cho admin lọc needsReview rồi đối soát tay.
            log.warn("Webhook PayOS orderCode {}: số tiền {} khác giao dịch {} — KHÔNG cấp gói, cần đối soát tay",
                    data.getOrderCode(), data.getAmount(), tx.getAmount());
            tx.setNeedsReview(true);
            tx.setNote("PayOS báo nhận " + data.getAmount() + " đ, khác đơn " + tx.getAmount() + " đ ("
                    + data.getTransactionDateTime() + ") — chưa cấp gói, cần đối soát");
            return;
        }
        markPaid(tx, parsePayosTime(data.getTransactionDateTime()));
    }

    @Override
    public String confirmWebhook(String url) {
        String target = url == null || url.isBlank() ? payOsProps.webhookUrl() : url;
        try {
            client().webhooks().confirm(target);
        } catch (PayOSException e) {
            throw new AppException(ErrorCode.PAYOS_ERROR, e.getMessage());
        }
        log.info("Đã đăng ký webhook PayOS: {}", target);
        return target;
    }

    // ------------------------------------------------------------------ cron
    /**
     * Đối soát mọi đơn PENDING đã quá 2 phút tuổi (đủ để webhook kịp về), KHÔNG có cận trên (P-04: máy chủ
     * tắt đúng giờ 24→25 h làm đơn bị bỏ quên mãi). Mỗi đơn một giao dịch riêng có khoá hàng (P-06): GET / webhook
     * vừa cấp xong thì cron thấy PAID và bỏ qua; một đơn lỗi không kéo cả lô rollback.
     */
    @Override
    @Scheduled(fixedDelayString = "${app.payos.sweep-ms:120000}", initialDelayString = "${app.payos.sweep-ms:120000}")
    public void sweepPendingTransactions() {
        if (payOS.getIfAvailable() == null) {
            return;
        }
        List<Long> orderCodes = txTemplate.execute(status -> transactionRepo
                .findByStatusAndCreatedAtBefore(TransactionStatus.PENDING, Instant.now(clock).minus(SWEEP_MIN_AGE))
                .stream().map(Transaction::getOrderCode).toList());
        int done = 0;
        for (Long orderCode : orderCodes == null ? List.<Long>of() : orderCodes) {
            try {
                txTemplate.executeWithoutResult(status -> transactionRepo.lockByOrderCode(orderCode)
                        .filter(t -> t.getStatus() == TransactionStatus.PENDING)
                        .ifPresent(this::reconcileWithPayOS));
                done++;
            } catch (RuntimeException e) {
                log.error("Đối soát đơn {} lỗi — bỏ qua, lần sau quét lại", orderCode, e);
            }
        }
        if (done > 0) {
            log.info("Đối soát {} giao dịch PENDING với PayOS", done);
        }
    }

    // ------------------------------------------------------------------ admin
    @Override
    @Transactional(readOnly = true)
    public PageResponse<TransactionAdminResponse> listTransactions(TransactionStatus status, String q,
                                                                   LocalDate from, LocalDate to, Boolean needsReview,
                                                                   int page, int size) {
        Pageable pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100),
                Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.DESC, "orderCode")));
        return PageResponse.of(transactionRepo.findAll(filter(status, q, from, to, needsReview), pageable),
                PaymentServiceImpl::toAdmin);
    }

    @Override
    @Transactional(readOnly = true)
    public TransactionDetailResponse getTransaction(long orderCode) {
        Transaction tx = transactionRepo.findByOrderCode(orderCode)
                .orElseThrow(() -> new AppException(ErrorCode.TRANSACTION_NOT_FOUND, String.valueOf(orderCode)));
        return toDetail(tx);
    }

    @Override
    @Transactional(readOnly = true)
    public TransactionStatsResponse stats(LocalDate from, LocalDate to) {
        Map<String, Long> count = new LinkedHashMap<>();
        for (TransactionStatus s : TransactionStatus.values()) {
            count.put(s.name(), 0L);
        }
        // Chốt với bot 12/11: đơn chưa trả tính theo ngày TẠO, đơn đã trả tính theo ngày TRẢ.
        // Đơn tạo tháng trước mà trả tháng này thì thuộc tháng này — đúng kỳ doanh thu.
        for (Transaction tx : transactionRepo.findAll(filter(null, null, from, to, null),
                Sort.by(Sort.Direction.DESC, "createdAt"))) {
            if (tx.getStatus() != TransactionStatus.PAID) {
                count.merge(tx.getStatus().name(), 1L, Long::sum);
            }
        }
        long paidAmount = 0;
        Map<LocalDate, long[]> byDay = new TreeMap<>();
        for (Transaction tx : transactionRepo.findAll(paidBetween(from, to),
                Sort.by(Sort.Direction.ASC, "paidAt"))) {
            count.merge(TransactionStatus.PAID.name(), 1L, Long::sum);
            paidAmount += tx.getAmount();
            long[] day = byDay.computeIfAbsent(tx.getPaidAt().atZone(ClockConfig.VN).toLocalDate(),
                    k -> new long[2]);
            day[0]++;
            day[1] += tx.getAmount();
        }
        List<TransactionStatsResponse.DayRow> days = byDay.entrySet().stream()
                .map(e -> new TransactionStatsResponse.DayRow(e.getKey(), e.getValue()[0], e.getValue()[1]))
                .toList();
        // ponytail: gom trong bộ nhớ, chuyển sang group by SQL khi > vài chục nghìn dòng
        return new TransactionStatsResponse(count, paidAmount, days);
    }

    /**
     * Bộ lọc admin: trạng thái, từ khoá (toàn số = orderCode, còn lại = email) và khoảng ngày theo giờ VN.
     * Dựng Specification thay vì @Query kiểu (:x is null or ...) — Postgres không suy được kiểu tham số null,
     * còn H2 vẫn xanh nên lỗi chỉ lộ trên production.
     */
    private static Specification<Transaction> filter(TransactionStatus status, String q, LocalDate from, LocalDate to,
                                                     Boolean needsReview) {
        return (root, query, cb) -> {
            List<Predicate> where = new ArrayList<>();
            if (status != null) {
                where.add(cb.equal(root.get("status"), status));
            }
            // 18/11/2026: hàng đợi soát tay — needsReview=true lọc đúng đơn cần đối soát / hoàn tiền.
            if (needsReview != null) {
                where.add(cb.equal(root.get("needsReview"), needsReview));
            }
            if (q != null && !q.isBlank()) {
                String term = q.trim();
                if (term.chars().allMatch(Character::isDigit)) {
                    try {
                        where.add(cb.equal(root.get("orderCode"), Long.valueOf(term)));
                    } catch (NumberFormatException tooLong) {
                        where.add(cb.disjunction());
                    }
                } else {
                    where.add(cb.like(cb.lower(root.get("account").get("email")),
                            "%" + term.toLowerCase(Locale.ROOT) + "%"));
                }
            }
            if (from != null) {
                where.add(cb.greaterThanOrEqualTo(root.get("createdAt"), from.atStartOfDay(ClockConfig.VN).toInstant()));
            }
            if (to != null) {
                where.add(cb.lessThan(root.get("createdAt"), to.plusDays(1).atStartOfDay(ClockConfig.VN).toInstant()));
            }
            return cb.and(where.toArray(new Predicate[0]));
        };
    }

    /** Doanh thu tính theo ngày TRẢ (paidAt, giờ VN), không theo ngày tạo — chốt với bot 12/11. */
    private static Specification<Transaction> paidBetween(LocalDate from, LocalDate to) {
        return (root, query, cb) -> {
            List<Predicate> where = new ArrayList<>();
            where.add(cb.equal(root.get("status"), TransactionStatus.PAID));
            if (from != null) {
                where.add(cb.greaterThanOrEqualTo(root.get("paidAt"), from.atStartOfDay(ClockConfig.VN).toInstant()));
            }
            if (to != null) {
                where.add(cb.lessThan(root.get("paidAt"), to.plusDays(1).atStartOfDay(ClockConfig.VN).toInstant()));
            }
            return cb.and(where.toArray(new Predicate[0]));
        };
    }

    @Override
    @Transactional
    public PaymentStatusResponse reconcile(long orderCode) {
        Transaction tx = transactionRepo.lockByOrderCode(orderCode)
                .orElseThrow(() -> new AppException(ErrorCode.TRANSACTION_NOT_FOUND, String.valueOf(orderCode)));
        if (tx.getStatus() == TransactionStatus.PENDING
                || (tx.getStatus() == TransactionStatus.PAID && isBlank(tx.getBankReference()))) {
            // Đơn PAID cũ chưa có mã ngân hàng (webhook đến trước khi có cột): hỏi PayOS để backfill.
            reconcileWithPayOS(tx);
        }
        return toStatus(tx);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** Cột ngân hàng dài 64: cắt bớt thay vì để lỗi DB kéo rollback cả webhook (tiền về mà không cấp gói). */
    private void setBankReference(Transaction tx, String reference) {
        if (isBlank(reference)) {
            return;
        }
        String value = reference.trim();
        if (value.length() > 64) {
            log.warn("PayOS orderCode {}: mã ngân hàng dài {} ký tự, cắt còn 64",
                    tx.getOrderCode(), value.length());
            value = value.substring(0, 64);
        }
        tx.setBankReference(value);
    }

    // ------------------------------------------------------------------ lõi
    /** Hỏi PayOS trạng thật của một giao dịch và áp vào. Lỗi mạng thì để nguyên, lần sau quét lại. */
    private void reconcileWithPayOS(Transaction tx) {
        PayOS client = payOS.getIfAvailable();
        if (client == null) {
            return;
        }
        try {
            PaymentLink link = client.paymentRequests().get(tx.getOrderCode());
            captureBankReference(tx, link);
            if (tx.getStatus() == TransactionStatus.PAID) {
                // Chỉ backfill mã ngân hàng: không được dùng link để lùi đơn đã PAID về FAILED.
                return;
            }
            String linkStatus = link.getStatus() == null ? "" : link.getStatus().name();
            switch (linkStatus) {
                case "PAID" -> markPaid(tx, Instant.now(clock));
                case "CANCELLED", "EXPIRED", "FAILED" -> tx.setStatus(TransactionStatus.FAILED);
                default -> { /* PENDING, PROCESSING, UNDERPAID…: chờ */ }
            }
        } catch (PayOSException e) {
            log.warn("Hỏi PayOS orderCode {} lỗi: {}", tx.getOrderCode(), e.getMessage());
        }
    }

    /**
     * PayOS trả mã giao dịch ngân hàng trong danh sách giao dịch của link. Lấy mã cuối (mới nhất);
     * chỉ điền khi chưa có — webhook là nguồn gốc và được phép ghi đè. Dùng khi webhook hụt hoặc cần
     * backfill đơn PAID cũ.
     */
    private void captureBankReference(Transaction tx, PaymentLink link) {
        if (!isBlank(tx.getBankReference())) {
            return;
        }
        List<vn.payos.model.v2.paymentRequests.Transaction> rows = link.getTransactions();
        if (rows == null || rows.isEmpty()) {
            return;
        }
        rows.stream()
                .map(vn.payos.model.v2.paymentRequests.Transaction::getReference)
                .filter(ref -> !isBlank(ref))
                .reduce((first, second) -> second)
                .ifPresent(ref -> setBankReference(tx, ref));
    }

    /** Idempotent. Gọi trong transaction đang giữ khoá hàng (lockByOrderCode) hoặc trong cron. */
    void markPaid(Transaction tx, Instant paidAt) {
        if (tx.getStatus() == TransactionStatus.PAID) {
            return;
        }
        if (tx.getStatus() == TransactionStatus.FAILED) {
            // Tiền về sau khi đơn đã huỷ / hết hạn: khách đã trả thì cấp hàng (Hưng chốt 09/10 "tự cấp gói"),
            // ghi note để admin thấy đây là đơn trả muộn. Ngoại lệ duy nhất của luật "trạng thái không lùi".
            log.warn("Giao dịch {} đã FAILED nhưng PayOS báo PAID — cấp hàng theo luật trả muộn", tx.getOrderCode());
            tx.setNote("Tiền về sau khi đơn đã FAILED (huỷ / hết hạn) — tự cấp hàng theo luật 09/10");
        }
        tx.setStatus(TransactionStatus.PAID);
        tx.setPaidAt(paidAt);
        if (tx.getPurpose() == TransactionPurpose.ADDON) {
            grantAddon(tx);
            return;
        }
        // Gói gốc trả muộn mà tài khoản ĐÃ có gói cùng loại từ đơn khác: không cấp trùng, chỉ đánh dấu
        // để admin hoàn tay (18/11/2026). Bình thường createPayment đã chặn 4008 nên hiếm khi tới đây.
        if (hasActivePlan(tx.getAccount().getId(), tx.getKind())) {
            log.warn("Giao dịch {} PAID nhưng tài khoản đã có gói {} — không cấp trùng, cần hoàn tay",
                    tx.getOrderCode(), tx.getKind());
            tx.setNeedsReview(true);
            tx.setNote("Tài khoản đã có gói " + tx.getKind()
                    + " từ đơn khác — không cấp trùng, cần hoàn tay");
            return;
        }
        Entitlement e = buildEntitlementFrom(tx);
        entitlementRepo.save(e);
        sendReceiptMail(tx, e);
        log.info("Giao dịch {} PAID, cấp gói {} cho tài khoản {}", tx.getOrderCode(), tx.getKind(), tx.getAccount().getId());
    }

    /**
     * Cấp pack slot trong CÙNG transaction của webhook. Idempotent theo {@code slot_addon.transaction_id}
     * (UNIQUE): webhook gọi lại hay GET trạng thái chạy song song không cộng hai lần.
     */
    private void grantAddon(Transaction tx) {
        if (tx.getId() != null && addonRepo.existsByTransaction_Id(tx.getId())) {
            log.info("Giao dịch {} đã cấp add-on trước đó — bỏ qua", tx.getOrderCode());
            return;
        }
        int packs = tx.getPacks() == null ? 0 : tx.getPacks();
        SlotAddon addon = new SlotAddon();
        addon.setAccount(tx.getAccount());
        addon.setKind(tx.getKind());
        addon.setSlots(packs * PlanServiceImpl.addonSlotsOf(tx.getKind()));
        addon.setTransaction(tx);
        addon.setCreatedAt(Instant.now(clock));
        addonRepo.save(addon);
        sendAddonReceiptMail(tx, addon);
        log.info("Giao dịch {} PAID, cấp {} slot add-on {} cho tài khoản {}", tx.getOrderCode(),
                addon.getSlots(), tx.getKind(), tx.getAccount().getId());
    }

    /**
     * Gói mua: ghi đơn rồi cấp quyền VĨNH VIỄN. Không đọc months từ đơn / Plan — đơn cũ có months cũng
     * bỏ qua, vì từ 18/11/2026 mọi gói bán ra đều không hạn.
     */
    private Entitlement buildEntitlementFrom(Transaction tx) {
        return entitlementFactory.createPermanent(tx.getAccount(), tx.getKind(),
                EntitlementSource.PAYMENT, tx, null, null);
    }

    private boolean hasActivePlan(UUID accountId, PlanKind kind) {
        LocalDate today = LocalDate.now(clock);
        return entitlementRepo.findTopByAccount_IdAndKindOrderByExpiresOnDesc(accountId, kind)
                .filter(e -> !e.getExpiresOn().isBefore(today))
                .isPresent();
    }

    private Transaction findOwnedTransaction(UUID accountId, long orderCode) {
        Transaction tx = transactionRepo.lockByOrderCode(orderCode)
                .orElseThrow(() -> new AppException(ErrorCode.TRANSACTION_NOT_FOUND, String.valueOf(orderCode)));
        if (!tx.getAccount().getId().equals(accountId)) {
            throw new AppException(ErrorCode.FORBIDDEN);
        }
        return tx;
    }

    private PayOS client() {
        PayOS c = payOS.getIfAvailable();
        if (c == null) {
            throw new AppException(ErrorCode.PAYOS_NOT_CONFIGURED);
        }
        return c;
    }

    /**
     * PayOS cần orderCode là số dương, duy nhất trong kênh, tối đa 9007199254740991.
     * Cách sinh: mili-giây hiện tại × 1000 + 3 chữ số ngẫu nhiên (≈1,8e15 < 9e15); trùng thì UNIQUE ở DB chặn.
     */
    private long generateOrderCode() {
        return Instant.now(clock).toEpochMilli() * 1000 + ThreadLocalRandom.current().nextInt(1000);
    }

    /** PayOS gửi "yyyy-MM-dd HH:mm:ss" theo giờ Việt Nam; đọc không ra thì lấy giờ hiện tại. */
    private Instant parsePayosTime(String s) {
        try {
            return LocalDateTime.parse(s, PAYOS_TIME).atZone(clock.getZone()).toInstant();
        } catch (Exception e) {
            return Instant.now(clock);
        }
    }

    /** Biên nhận: phát sự kiện, MailService gửi SAU KHI COMMIT — rollback thì không có mail. */
    private void sendReceiptMail(Transaction tx, Entitlement e) {
        Account a = tx.getAccount();
        events.publishEvent(new OutgoingMail(a.getEmail(), "Biên nhận thanh toán FinTeen #" + tx.getOrderCode(),
                """
                        <p>Chào %s,</p>
                        <p>FinTeen đã nhận thanh toán của bạn.</p>
                        <ul>
                        <li>Mã đơn: <b>%d</b></li>
                        <li>Gói: <b>%s</b> (%s)</li>
                        <li>Số tiền: <b>%s đ</b></li>
                        <li>Thanh toán lúc: %s</li>
                        <li>Thời hạn gói: %s</li>
                        </ul>
                        <p>Thắc mắc về giao dịch, trả lời mail này kèm mã đơn.</p>
                        """.formatted(AuthServiceImpl.escape(a.getDisplayName()), tx.getOrderCode(),
                        planLabel(tx.getKind()), tx.getPurpose() == TransactionPurpose.RENEW ? "gia hạn" : "mua mới",
                        String.format(Locale.ROOT, "%,d", tx.getAmount()).replace(',', '.'),
                        DMY_HM.format(tx.getPaidAt().atZone(clock.getZone())),
                        termLabel(e))));
    }

    /** Biên nhận pack: hàng, số slot cộng thêm, TỔNG VÍ sau khi cộng, số tiền, mã đơn (18/11/2026 §8). */
    private void sendAddonReceiptMail(Transaction tx, SlotAddon addon) {
        Account a = tx.getAccount();
        int base = tx.getKind() == PlanKind.PARENT
                ? SlotQuotaService.PARENT_BASE_SLOTS : SlotQuotaService.TEACHER_BASE_SLOTS;
        long total = base + addonRepo.sumSlots(a.getId(), tx.getKind());
        int packs = tx.getPacks() == null ? 0 : tx.getPacks();
        events.publishEvent(new OutgoingMail(a.getEmail(), "Biên nhận thanh toán FinTeen #" + tx.getOrderCode(),
                """
                        <p>Chào %s,</p>
                        <p>FinTeen đã nhận thanh toán của bạn.</p>
                        <ul>
                        <li>Mã đơn: <b>%d</b></li>
                        <li>Hàng: <b>%d pack slot %s</b> (+%d slot, vĩnh viễn)</li>
                        <li>Số tiền: <b>%s đ</b></li>
                        <li>Thanh toán lúc: %s</li>
                        <li>Tổng ví sau khi cộng: <b>%d slot</b></li>
                        </ul>
                        <p>Thắc mắc về giao dịch, trả lời mail này kèm mã đơn.</p>
                        """.formatted(AuthServiceImpl.escape(a.getDisplayName()), tx.getOrderCode(),
                        packs, planLabel(tx.getKind()), addon.getSlots(),
                        String.format(Locale.ROOT, "%,d", tx.getAmount()).replace(',', '.'),
                        DMY_HM.format(tx.getPaidAt().atZone(clock.getZone())), total)));
    }

    /** Gói mua là vĩnh viễn — đừng in "01/01/9999" cho khách; chỉ đơn admin cấp tay mới có ngày. */
    private static String termLabel(Entitlement e) {
        if (EntitlementFactory.PERMANENT_UNTIL.equals(e.getExpiresOn())) {
            return "vĩnh viễn";
        }
        return DMY.format(e.getStartsOn()) + " – " + DMY.format(e.getExpiresOn());
    }

    public static String planLabel(PlanKind kind) {
        return kind == PlanKind.PARENT ? "Phụ huynh" : "Giáo viên";
    }

    private PaymentResponse toPaymentResponse(Transaction tx) {
        return new PaymentResponse(tx.getOrderCode(), tx.getQrCode(), tx.getBankBin(), tx.getBankAccountNumber(),
                tx.getBankAccountName(), tx.getAmount(), tx.getTransferNote(), tx.getExpiresAt());
    }

    private static PaymentStatusResponse toStatus(Transaction tx) {
        boolean pending = tx.getStatus() == TransactionStatus.PENDING;
        return new PaymentStatusResponse(tx.getOrderCode(), tx.getStatus().name(), tx.getAmount(), tx.getPaidAt(),
                pending ? tx.getQrCode() : null,
                pending ? tx.getBankBin() : null,
                pending ? tx.getBankAccountNumber() : null,
                pending ? tx.getBankAccountName() : null,
                pending ? tx.getTransferNote() : null,
                pending ? tx.getExpiresAt() : null);
    }

    /** Dùng chung với màn chi tiết tài khoản (AdminServiceImpl) — cùng một dạng dòng giao dịch. */
    static TransactionAdminResponse toAdmin(Transaction tx) {
        return new TransactionAdminResponse(tx.getOrderCode(), tx.getAccount().getId(), tx.getAccount().getEmail(),
                tx.getKind().name(), tx.getPurpose().name(), tx.getAmount(), tx.getMonths(), tx.getStatus().name(),
                tx.getCreatedAt(), tx.getPaidAt(), tx.isNeedsReview(), tx.getNote(), tx.getBankReference(),
                tx.getPacks(), tx.getExpiresAt());
    }

    private static TransactionDetailResponse toDetail(Transaction tx) {
        return new TransactionDetailResponse(tx.getOrderCode(), tx.getAccount().getId(), tx.getAccount().getEmail(),
                tx.getKind().name(), tx.getPurpose().name(), tx.getAmount(), tx.getMonths(), tx.getStatus().name(),
                tx.getCreatedAt(), tx.getPaidAt(), tx.isNeedsReview(), tx.getNote(),
                tx.getGatewayRef(), tx.getTransferNote(), tx.getExpiresAt(), tx.getBankReference());
    }
}
