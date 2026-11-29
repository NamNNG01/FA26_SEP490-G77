package com.examprep.services;

import com.examprep.dto.PageResponse;
import com.examprep.dto.ResponseCode;
import com.examprep.dto.student.PaymentResponses;
import com.examprep.entities.*;
import com.examprep.exceptions.BadRequestException;
import com.examprep.exceptions.BaseException;
import com.examprep.exceptions.ResourceConflictException;
import com.examprep.exceptions.ResourceNotFoundException;
import com.examprep.repositories.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentServiceImpl implements PaymentService {
    private static final BigDecimal MIN_PAYOS_AMOUNT = BigDecimal.valueOf(2000);
    // A checkout spans PayOS calls, so the per-user serialisation lives in the app, not a DB lock.
    private static final int CHECKOUT_LOCK_STRIPES = 64;
    private static final ReentrantLock[] CHECKOUT_LOCKS = new ReentrantLock[CHECKOUT_LOCK_STRIPES];

    static {
        for (int i = 0; i < CHECKOUT_LOCKS.length; i++) {
            CHECKOUT_LOCKS[i] = new ReentrantLock();
        }
    }

    private final PaymentRepository payments;
    private final SubscriptionPlanRepository plans;
    private final UserSubscriptionRepository subscriptions;
    private final CourseRepository courses;
    private final EnrollmentRepository enrollments;
    private final DiscountRepository discounts;
    private final UserDiscountRepository userDiscounts;
    private final PaymentTransactionService transactions;
    private final PayosClient payos;
    private final ObjectMapper json;

    @Override
    @Transactional(readOnly = true)
    public List<PaymentResponses.Plan> plans(Long currentUserId) {
        Long activePlan = currentUserId == null ? null : subscriptions.findActiveSubscriptionByUser(currentUserId, Instant.now())
                .map(s -> s.getPlan().getPlanId()).orElse(null);
        List<SubscriptionPlan> active = plans.findByIsActiveTrueAndDeletedAtIsNullOrderBySortOrderAscPlanIdAsc();
        // No is_recommended column exists: recommend the cheapest paid plan (the first upgrade step).
        BigDecimal cheapestPaid = active.stream()
                .map(SubscriptionPlan::getPrice)
                .filter(price -> price != null && price.signum() > 0)
                .min(BigDecimal::compareTo)
                .orElse(null);
        return active.stream().map(plan -> new PaymentResponses.Plan(plan.getPlanId(), plan.getPlanName(),
                plan.getPrice(), plan.getDurationDays(), parseFeatures(plan.getFeaturesJson()),
                plan.getPrice() != null && plan.getPrice().signum() > 0
                        && cheapestPaid != null && plan.getPrice().compareTo(cheapestPaid) == 0,
                activePlan != null
                        ? Objects.equals(activePlan, plan.getPlanId())
                        : (currentUserId != null && plan.getPrice() != null && plan.getPrice().signum() == 0))).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public PaymentResponses.Current current(Long userId) {
        return subscriptions.findActiveSubscriptionByUser(userId, Instant.now()).map(s -> {
            long days = Math.max(0, (long) Math.ceil((s.getEndDate().toEpochMilli() - Instant.now().toEpochMilli()) / 86400000.0));
            return new PaymentResponses.Current(s.getSubscriptionId(), s.getPlan().getPlanId(), s.getPlan().getPlanName(),
                    s.getStatus(), s.getPlan().getPrice(), s.getStartDate(), s.getEndDate(), days,
                    com.examprep.services.admin.AdminSubscriptionPlanService.featureKeys(s.getPlan()));
        }).orElseGet(() -> plans.findByPlanNameIgnoreCaseAndDeletedAtIsNull("Free Plan")
                .map(plan -> new PaymentResponses.Current(null, plan.getPlanId(), plan.getPlanName(), "ACTIVE",
                        plan.getPrice(), null, null, 0,
                        com.examprep.services.admin.AdminSubscriptionPlanService.featureKeys(plan)))
                .orElse(new PaymentResponses.Current(null, null, "Free", "ACTIVE", BigDecimal.ZERO,
                        null, null, 0, List.of())));
    }

    @Override
    public PaymentResponses.Checkout checkout(Long userId, Long courseId, Long planId, String discountCode) {
        // One student cannot run two checkouts concurrently: the scan/reuse/cancel/create sequence
        // must see the link the other call is about to issue.
        ReentrantLock lock = CHECKOUT_LOCKS[Math.floorMod(Long.hashCode(userId), CHECKOUT_LOCKS.length)];
        lock.lock();
        try {
            return doCheckout(userId, courseId, planId, discountCode);
        } finally {
            lock.unlock();
        }
    }

    private PaymentResponses.Checkout doCheckout(Long userId, Long courseId, Long planId, String discountCode) {
        if ((courseId == null) == (planId == null)) {
            throw new BadRequestException(ResponseCode.VALIDATION_ERROR, "Exactly one of courseId or planId is required");
        }
        String type = courseId != null ? Payment.COURSE : Payment.SUBSCRIPTION;
        Long refId;
        String title;
        BigDecimal original;
        if (courseId != null) {
            Course course = courses.findDetail(courseId).filter(c -> Boolean.TRUE.equals(c.getIsPublished()))
                    .orElseThrow(() -> new ResourceNotFoundException("Course not found"));
            if (course.getPrice().signum() <= 0) throw new BaseException(ResponseCode.COURSE_NOT_FREE, "Free courses must use EN-02 enrollment");
            if (enrollments.existsByCourse_CourseIdAndUser_UserIdAndStatus(courseId, userId, Enrollment.STATUS_ACTIVE))
                throw new BaseException(ResponseCode.ALREADY_ENROLLED);
            refId = courseId; title = course.getTitle(); original = course.getPrice();
        } else {
            SubscriptionPlan plan = plans.findByPlanIdAndIsActiveTrueAndDeletedAtIsNull(planId)
                    .orElseThrow(() -> new ResourceNotFoundException("Subscription plan not found"));
            if (plan.getPrice().signum() <= 0) throw new ResourceConflictException("Free plan does not require checkout");
            refId = planId; title = plan.getPlanName(); original = plan.getPrice();
        }
        List<Payment> pending = payments.findByUserUserIdAndTypeAndRefIdAndStatusOrderByPaymentIdDesc(
                userId, type, refId, Payment.PENDING);
        Instant now = Instant.now();
        List<Payment> livePending = new java.util.ArrayList<>();
        for (Payment previous : pending) {
            if (previous.getExpiresAt() != null && !previous.getExpiresAt().isAfter(now)) {
                transactions.expireIfDue(previous.getOrderCode(), false);
            } else {
                livePending.add(previous);
            }
        }
        // One live link per target: reuse the previous PENDING checkout when nothing changed BEFORE
        // checking usage caps (its own reservation counts toward usedCount).
        Payment reusable = null;
        for (Payment previous : livePending) {
            if (sameDiscount(previous.getDiscount(), discountCode)
                    && previous.getCheckoutUrl() != null && previous.getExpiresAt() != null
                    && previous.getExpiresAt().isAfter(now.plusSeconds(120))) {
                reusable = previous;
                break;
            }
        }
        if (reusable != null) {
            for (Payment other : livePending) {
                if (!other.getPaymentId().equals(reusable.getPaymentId())
                        && !cancelPreviousPending(userId, other)
                        && (other.getExpiresAt() == null || other.getExpiresAt().isAfter(Instant.now()))) {
                    throw new BaseException(ResponseCode.PAYMENT_PROVIDER_ERROR,
                            "Payment provider could not cancel the previous pending payment");
                }
            }
            BigDecimal pendingDiscount = reusable.getDiscountAmount() == null ? BigDecimal.ZERO : reusable.getDiscountAmount();
            return checkoutPayload(reusable.getOrderCode(), type, refId, reusable.getTitle(),
                    reusable.getAmount().add(pendingDiscount), pendingDiscount, reusable.getAmount(),
                    reusable.getCheckoutUrl(), reusable.getQrCodeUrl(), reusable.getExpiresAt());
        }
        boolean userHoldsSameDiscount = discountCode != null && !discountCode.isBlank()
                && livePending.stream().anyMatch(p -> Boolean.TRUE.equals(p.getDiscountReserved())
                        && p.getDiscount() != null && sameDiscount(p.getDiscount(), discountCode));
        Discount discount = discountCode == null || discountCode.isBlank() ? null
                : validatedDiscount(userId, discountCode, type, original, userHoldsSameDiscount);
        BigDecimal discountAmount = discount == null ? BigDecimal.ZERO : calculateDiscount(discount, original);
        BigDecimal total = original.subtract(discountAmount).max(BigDecimal.ZERO).setScale(0, RoundingMode.HALF_UP);
        if (total.compareTo(MIN_PAYOS_AMOUNT) < 0) {
            throw new ResourceConflictException("Final payment amount after discount must be at least 2,000 VND");
        }
        for (Payment previous : livePending) {
            if (!cancelPreviousPending(userId, previous)
                    && (previous.getExpiresAt() == null || previous.getExpiresAt().isAfter(Instant.now()))) {
                // Two live links would let the student pay twice.
                throw new BaseException(ResponseCode.PAYMENT_PROVIDER_ERROR,
                        "Payment provider could not cancel the previous pending payment");
            }
        }
        Instant expiresAt = Instant.now().plus(30, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS);
        // Epoch seconds alone collide when a student replaces a pending link for the same target
        // within one second, and order_code is unique.
        String orderCode = type + "-" + refId + "-USER" + userId + "-" + Instant.now().toEpochMilli()
                + "-" + UUID.randomUUID().toString().substring(0, 8);
        Payment payment;
        try {
            payment = transactions.createPending(userId, orderCode, type, refId, title, total, discountAmount, discount, expiresAt);
        } catch (DataIntegrityViolationException ex) {
            // A concurrent checkout won the one-pending-link/one-discount-reservation race.
            throw new ResourceConflictException("A checkout for this item is already in progress");
        }
        try {
            PayosClient.Link link = payos.create(payment.getPayosOrderCode(), total.intValueExact(), title + " " + orderCode, expiresAt);
            transactions.attachPayosLink(orderCode, link);
            return checkoutPayload(orderCode, type, refId, title, original, discountAmount, total,
                    link.checkoutUrl(), link.qrCode(), expiresAt);
        } catch (RuntimeException ex) {
            transactions.markCheckoutFailed(orderCode);
            log.warn("Payment checkout provider call failed for payment {}: {}", payment.getPaymentId(), ex.getMessage());
            throw new BaseException(ResponseCode.PAYMENT_PROVIDER_ERROR, "Payment provider could not create checkout");
        }
    }

    @Override
    public PaymentResponses.Cancelled cancel(Long userId, String orderCode) {
        Payment payment = payments.findByOrderCodeAndUserUserId(orderCode, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found"));
        if (Payment.SUCCEEDED.equals(payment.getStatus())) throw new ResourceConflictException("Payment already succeeded");
        if (!Payment.PENDING.equals(payment.getStatus()) && !Payment.CANCELLED.equals(payment.getStatus())) {
            throw new ResourceConflictException("Payment cannot be cancelled in status " + payment.getStatus());
        }
        if (Payment.PENDING.equals(payment.getStatus())) {
            if (payment.getPayosOrderCode() != null) {
                try {
                    payos.cancel(payment.getPayosOrderCode());
                } catch (RuntimeException ex) {
                    log.warn("PayOS could not cancel payment {}", payment.getPaymentId());
                    throw new BaseException(ResponseCode.PAYMENT_PROVIDER_ERROR,
                            "Payment provider could not cancel the payment");
                }
            }
            transactions.cancel(userId, orderCode);
        }
        return new PaymentResponses.Cancelled(orderCode, Payment.CANCELLED);
    }

    /** Close abandoned unpaid links even if the student never polls for their status. */
    @Scheduled(initialDelayString = "${app.payments.reservation-sweep-ms:600000}",
            fixedDelayString = "${app.payments.reservation-sweep-ms:600000}")
    public void expireUnpaidCheckouts() {
        transactions.expireDuePayments();
    }

    @Override
    public PaymentResponses.PaymentState status(Long userId, String orderCode) {
        PaymentRepository.StatusRow payment = readStatus(userId, orderCode);
        boolean pending = Payment.PENDING.equals(payment.getStatus());
        if (pending || Payment.EXPIRED.equals(payment.getStatus())) {
            boolean providerExpired = payment.getPayosOrderCode() != null
                    && reconcileWithProvider(orderCode, payment.getPayosOrderCode());
            if (pending && (providerExpired
                    || (payment.getExpiresAt() != null && !payment.getExpiresAt().isAfter(Instant.now())))) {
                transactions.expireIfDue(orderCode, providerExpired);
            }
            // A webhook can also finish while PayOS is being queried or the link is being expired.
            payment = readStatus(userId, orderCode);
        }
        return new PaymentResponses.PaymentState(orderCode, payment.getStatus(), payment.getPaidAt(), payment.getExpiresAt());
    }

    @Override
    public Optional<PaymentResponses.PaymentState> latestCourseCheckout(Long userId, Long courseId) {
        return payments.findFirstByUserUserIdAndTypeAndRefIdOrderByPaymentIdDesc(userId, Payment.COURSE, courseId)
                .map(payment -> status(userId, payment.getOrderCode()));
    }

    private PaymentRepository.StatusRow readStatus(Long userId, String orderCode) {
        // Read scalar fields so the subsequent write lock cannot reuse a stale managed Payment.
        return payments.findStatus(orderCode, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found"));
    }

    /**
     * A transfer PayOS already captured grants access even when its webhook could not reach this deployment
     * (localhost development, closed firewall, lost delivery). A provider hiccup leaves the local state alone;
     * the next poll retries.
     */
    private boolean reconcileWithProvider(String orderCode, long payosOrderCode) {
        PayosClient.RemotePayment remote;
        try {
            remote = payos.fetch(payosOrderCode);
        } catch (RuntimeException ex) {
            log.warn("PayOS status lookup failed for order {}", orderCode, ex);
            return false;
        }
        if (remote != null && "PAID".equalsIgnoreCase(remote.status())
                && transactions.reconcilePaid(orderCode, remote.amountPaid(), remote.raw())) {
            log.info("Order {} confirmed through the PayOS status API", orderCode);
        }
        return remote != null && (Payment.EXPIRED.equalsIgnoreCase(remote.status())
                || Payment.CANCELLED.equalsIgnoreCase(remote.status()));
    }

    @Override
    @Transactional(readOnly = true)
    public PaymentResponses.Discount validateDiscount(Long userId, String code, Long courseId, Long planId) {
        if ((courseId == null) == (planId == null)) throw new BadRequestException(ResponseCode.VALIDATION_ERROR, "Provide exactly one courseId or planId");
        BigDecimal price;
        String type;
        if (courseId != null) {
            Course course = courses.findDetail(courseId).filter(c -> Boolean.TRUE.equals(c.getIsPublished()))
                    .orElseThrow(() -> new ResourceNotFoundException("Course not found"));
            price = course.getPrice(); type = Payment.COURSE;
        } else {
            SubscriptionPlan plan = plans.findAvailable(planId)
                    .filter(p -> !Boolean.FALSE.equals(p.getIsActive()))
                    .orElseThrow(() -> new ResourceNotFoundException("Subscription plan not found"));
            price = plan.getPrice(); type = Payment.SUBSCRIPTION;
        }
        try {
            Discount discount = validatedDiscount(userId, code, type, price, false);
            BigDecimal discountAmount = calculateDiscount(discount, price);
            BigDecimal finalPrice = price.subtract(discountAmount).max(BigDecimal.ZERO).setScale(0, RoundingMode.HALF_UP);
            if (finalPrice.compareTo(MIN_PAYOS_AMOUNT) < 0) {
                return new PaymentResponses.Discount(false, null, BigDecimal.ZERO,
                        price.setScale(0, RoundingMode.HALF_UP), null,
                        "Final payment amount after discount must be at least 2,000 VND");
            }
            BigDecimal percent = "PERCENT".equalsIgnoreCase(discount.getDiscountType()) ? discount.getPercent() : null;
            return new PaymentResponses.Discount(true, percent, discountAmount, finalPrice,
                    discount.getExpiresAt(), null);
        } catch (BaseException ex) {
            return new PaymentResponses.Discount(false, null, BigDecimal.ZERO, price.setScale(0, RoundingMode.HALF_UP), null, ex.getMessage());
        }
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<PaymentResponses.PaymentItem> history(Long userId, int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw new BadRequestException("page must be >= 0 and size between 1 and 100");
        Page<Payment> result = payments.findByUserUserIdOrderByCreatedAtDesc(userId, PageRequest.of(page, size));
        return PageResponse.of(result, result.getContent().stream().map(p -> new PaymentResponses.PaymentItem(
                p.getOrderCode(), p.getType(), p.getRefId(), p.getTitle(), p.getAmount(), p.getStatus(), p.getCreatedAt(), p.getPaidAt())).toList());
    }

    @Override
    public boolean webhook(JsonNode payload) {
        if (!payos.verifyWebhook(payload)) return false;
        // Spec 17.3 rule 4: every authenticated webhook answers 200, whatever it says about our
        // records (unknown order, gateway failure code or amount mismatch), so PayOS stops retrying.
        if (!transactions.completeWebhook(payload))
            log.warn("Authenticated PayOS webhook had no effect on our records (code={}, known order=false or amount mismatch)",
                    payload == null ? null : payload.path("code").asText(null));
        return true;
    }

    private Discount validatedDiscount(Long userId, String code, String type, BigDecimal price, boolean userHoldsSameDiscount) {
        Discount discount = discounts.findByCodeIgnoreCaseAndDeletedAtIsNull(code.strip())
                .orElseThrow(() -> new BaseException(ResponseCode.INVALID_DISCOUNT_CODE, "Discount code does not exist"));
        Instant now = Instant.now();
        if (!Boolean.TRUE.equals(discount.getIsActive())) {
            throw new BaseException(ResponseCode.INVALID_DISCOUNT_CODE, "Discount is inactive");
        }
        if (discount.getStartAt() != null && discount.getStartAt().isAfter(now)) {
            throw new BaseException(ResponseCode.INVALID_DISCOUNT_CODE, "Discount has not started yet");
        }
        if (discount.getExpiresAt() != null && discount.getExpiresAt().isBefore(now)) {
            throw new BaseException(ResponseCode.INVALID_DISCOUNT_CODE, "Discount is expired");
        }
        if (!userHoldsSameDiscount && discount.getUsedCount() >= discount.getUsageLimit()) {
            throw new BaseException(ResponseCode.INVALID_DISCOUNT_CODE, "Discount usage limit reached");
        }
        if (discount.getMinOrderAmount() != null && price.compareTo(discount.getMinOrderAmount()) < 0) {
            throw new BaseException(ResponseCode.INVALID_DISCOUNT_CODE, "Order amount is below minimum discount requirement (" + discount.getMinOrderAmount() + ")");
        }
        if (!"ALL".equalsIgnoreCase(discount.getAppliesTo()) && !type.equalsIgnoreCase(discount.getAppliesTo())) {
            throw new BaseException(ResponseCode.INVALID_DISCOUNT_CODE, "Discount does not apply to this item type (" + discount.getAppliesTo() + ")");
        }
        String accessType = discount.getAccessType() != null ? discount.getAccessType() : "PUBLIC";
        if ("CLAIM_REQUIRED".equalsIgnoreCase(accessType)) {
            UserDiscount ud = userDiscounts.findFirstByUserUserIdAndDiscountDiscountIdAndIsUsedFalse(userId, discount.getDiscountId())
                    .orElse(null);
            if (ud == null) {
                if (userDiscounts.existsByUserUserIdAndDiscountDiscountIdAndIsUsedTrue(userId, discount.getDiscountId())) {
                    throw new BaseException(ResponseCode.INVALID_DISCOUNT_CODE, "Discount has already been used by user");
                } else {
                    throw new BaseException(ResponseCode.INVALID_DISCOUNT_CODE, "Discount code requires claim");
                }
            }
        } else {
            if (userDiscounts.existsByUserUserIdAndDiscountDiscountIdAndIsUsedTrue(userId, discount.getDiscountId())) {
                throw new BaseException(ResponseCode.INVALID_DISCOUNT_CODE, "Discount has already been used by user");
            }
        }
        return discount;
    }

    private BigDecimal calculateDiscount(Discount discount, BigDecimal price) {
        BigDecimal amount;
        if ("PERCENT".equalsIgnoreCase(discount.getDiscountType())) {
            BigDecimal percent = discount.getPercent() == null ? discount.getValue() : discount.getPercent();
            amount = price.multiply(percent).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        } else {
            amount = discount.getValue();
        }
        if (discount.getMaxDiscountAmount() != null) amount = amount.min(discount.getMaxDiscountAmount());
        return amount.max(BigDecimal.ZERO).min(price).setScale(0, RoundingMode.HALF_UP);
    }

    private List<String> parseFeatures(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        try { return json.readerForListOf(String.class).readValue(raw); }
        catch (Exception ex) { return List.of(); }
    }

    private static PaymentResponses.Checkout checkoutPayload(String orderCode, String type, Long refId, String title,
                                                             BigDecimal original, BigDecimal discountAmount,
                                                             BigDecimal total, String paymentUrl, String qrCode,
                                                             Instant expiresAt) {
        boolean course = Payment.COURSE.equals(type);
        return new PaymentResponses.Checkout(orderCode,
                course ? refId : null, course ? title : null,
                course ? null : refId, course ? null : title,
                original, discountAmount, total, paymentUrl, qrCode, expiresAt);
    }

    private static boolean sameDiscount(Discount existing, String requestedCode) {
        String existingCode = existing == null ? null : existing.getCode();
        if (requestedCode == null || requestedCode.isBlank()) {
            return existingCode == null;
        }
        return existingCode != null && existingCode.equalsIgnoreCase(requestedCode.strip());
    }

    /**
     * A previous channel is only abandoned locally after PayOS confirms the cancel; otherwise it
     * stays PENDING so a late payment still activates the purchase through the webhook.
     */
    private boolean cancelPreviousPending(Long userId, Payment payment) {
        if (payment.getPayosOrderCode() != null) {
            try {
                payos.cancel(payment.getPayosOrderCode());
            } catch (RuntimeException ex) {
                log.warn("PayOS could not cancel previous payment {}; leaving it payable", payment.getPaymentId());
                return false;
            }
        }
        try {
            transactions.cancel(userId, payment.getOrderCode());
        } catch (RuntimeException ex) {
            log.warn("Could not close previous payment {}", payment.getPaymentId());
        }
        return true;
    }
}
