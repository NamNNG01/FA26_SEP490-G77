package com.examprep.services;

import com.examprep.dto.PageResponse;
import com.examprep.dto.student.PaymentResponses;
import com.examprep.entities.Course;
import com.examprep.entities.Discount;
import com.examprep.entities.Payment;
import com.examprep.entities.SubscriptionPlan;
import com.examprep.entities.UserSubscription;
import com.examprep.exceptions.BadRequestException;
import com.examprep.exceptions.BaseException;
import com.examprep.exceptions.ResourceConflictException;
import com.examprep.exceptions.ResourceNotFoundException;
import com.examprep.repositories.CourseRepository;
import com.examprep.repositories.DiscountRepository;
import com.examprep.repositories.EnrollmentRepository;
import com.examprep.repositories.PaymentRepository;
import com.examprep.repositories.SubscriptionPlanRepository;
import com.examprep.repositories.UserDiscountRepository;
import com.examprep.repositories.UserSubscriptionRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    @Mock private PaymentRepository paymentRepository;
    @Mock private SubscriptionPlanRepository planRepository;
    @Mock private UserSubscriptionRepository subscriptionRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private EnrollmentRepository enrollmentRepository;
    @Mock private DiscountRepository discountRepository;
    @Mock private UserDiscountRepository userDiscountRepository;
    @Mock private PaymentTransactionService transactionService;
    @Mock private PayosClient payosClient;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private PaymentServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new PaymentServiceImpl(
                paymentRepository, planRepository, subscriptionRepository,
                courseRepository, enrollmentRepository, discountRepository,
                userDiscountRepository, transactionService, payosClient, objectMapper
        );
    }

    @Test
    @DisplayName("[Normal] plans & current - marks recommended and current subscription plan")
    void plansAndCurrent_whenSubscriberExists_shouldReturnMarkedPlansAndCurrent() {
        // Arrange
        SubscriptionPlan free = SubscriptionPlan.builder()
                .planId(1L).planName("Free Plan").price(BigDecimal.ZERO).durationDays(0).isActive(true).build();
        SubscriptionPlan pro = SubscriptionPlan.builder()
                .planId(2L).planName("Pro").price(new BigDecimal("99000")).durationDays(30)
                .featuresJson("[\"AI_FLASHCARD\"]").isActive(true).build();
        UserSubscription sub = UserSubscription.builder()
                .subscriptionId(50L).plan(pro).status("ACTIVE")
                .startDate(Instant.now().minusSeconds(3600))
                .endDate(Instant.now().plusSeconds(86400 * 10L)).build();

        when(subscriptionRepository.findActiveSubscriptionByUser(eq(100L), any())).thenReturn(Optional.of(sub));
        when(planRepository.findByIsActiveTrueAndDeletedAtIsNullOrderBySortOrderAscPlanIdAsc())
                .thenReturn(List.of(free, pro));

        // Act
        List<PaymentResponses.Plan> plans = service.plans(100L);
        PaymentResponses.Current current = service.current(100L);

        // Assert
        assertEquals(2, plans.size());
        assertFalse(plans.get(0).isCurrent());
        assertTrue(plans.get(1).isRecommended());
        assertTrue(plans.get(1).isCurrent());
        assertEquals(50L, current.subscriptionId());
        assertEquals("Pro", current.planName());
    }

    @Test
    @DisplayName("[Normal] checkout - creates new PayOS checkout link for published paid course")
    void checkout_whenValidPaidCourse_shouldCreatePaymentAndAttachLink() {
        // Arrange
        Course course = Course.builder()
                .courseId(10L).title("Java Masterclass").price(new BigDecimal("250000")).isPublished(true).build();
        Payment pending = Payment.builder()
                .paymentId(1L).orderCode("COURSE-10-USER100").payosOrderCode(12345L)
                .status(Payment.PENDING).amount(new BigDecimal("250000")).build();

        when(courseRepository.findDetail(10L)).thenReturn(Optional.of(course));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(10L, 100L, "ACTIVE"))
                .thenReturn(false);
        when(paymentRepository.findByUserUserIdAndTypeAndRefIdAndStatusOrderByPaymentIdDesc(
                100L, Payment.COURSE, 10L, Payment.PENDING)).thenReturn(List.of());
        when(transactionService.createPending(eq(100L), anyString(), eq(Payment.COURSE), eq(10L),
                eq("Java Masterclass"), eq(new BigDecimal("250000")), eq(BigDecimal.ZERO), isNull(), any()))
                .thenReturn(pending);
        when(payosClient.create(eq(12345L), eq(250000), anyString(), any()))
                .thenReturn(new PayosClient.Link("https://pay.os/url", "qr-data", "link-1"));

        // Act
        PaymentResponses.Checkout checkout = service.checkout(100L, 10L, null, null);

        // Assert
        assertEquals(10L, checkout.courseId());
        assertEquals("https://pay.os/url", checkout.paymentUrl());
        verify(transactionService, times(1)).attachPayosLink(anyString(), any());
    }

    @Test
    @DisplayName("[Abnormal] checkout - rejects invalid target combinations or already enrolled course")
    void checkout_whenInvalidTargetOrAlreadyEnrolled_shouldThrow() {
        // Both null or both set
        assertThrows(BadRequestException.class, () -> service.checkout(100L, null, null, null));
        assertThrows(BadRequestException.class, () -> service.checkout(100L, 1L, 2L, null));

        // Already enrolled
        Course course = Course.builder().courseId(1L).price(new BigDecimal("50000")).isPublished(true).build();
        when(courseRepository.findDetail(1L)).thenReturn(Optional.of(course));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(1L, 100L, "ACTIVE"))
                .thenReturn(true);
        assertThrows(BaseException.class, () -> service.checkout(100L, 1L, null, null));
    }

    @Test
    @DisplayName("[Normal] cancel & history - cancels PENDING payment and returns paged history")
    void cancelAndHistory_whenValid_shouldCancelAndReturnPage() {
        // Arrange
        Payment payment = Payment.builder()
                .paymentId(9L).orderCode("ORD-9").payosOrderCode(999L).status(Payment.PENDING)
                .type(Payment.COURSE).refId(10L).title("Java").amount(new BigDecimal("100000"))
                .createdAt(Instant.now()).build();
        when(paymentRepository.findByOrderCodeAndUserUserId("ORD-9", 100L)).thenReturn(Optional.of(payment));
        when(paymentRepository.findByUserUserIdOrderByCreatedAtDesc(eq(100L), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(payment)));

        // Act
        PaymentResponses.Cancelled cancelled = service.cancel(100L, "ORD-9");
        PageResponse<PaymentResponses.PaymentItem> history = service.history(100L, 0, 10);

        // Assert
        assertEquals(Payment.CANCELLED, cancelled.status());
        verify(payosClient, times(1)).cancel(999L);
        verify(transactionService, times(1)).cancel(100L, "ORD-9");
        assertEquals(1, history.getContent().size());
    }

    @Test
    @DisplayName("[Abnormal] cancel - throws ResourceConflictException when already SUCCEEDED or not found")
    void cancel_whenSucceededOrMissing_shouldThrow() {
        // Missing
        when(paymentRepository.findByOrderCodeAndUserUserId("MISSING", 100L)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class, () -> service.cancel(100L, "MISSING"));

        // Already SUCCEEDED
        Payment paid = Payment.builder().orderCode("ORD-1").status(Payment.SUCCEEDED).build();
        when(paymentRepository.findByOrderCodeAndUserUserId("ORD-1", 100L)).thenReturn(Optional.of(paid));
        assertThrows(ResourceConflictException.class, () -> service.cancel(100L, "ORD-1"));
    }

    @Test
    @DisplayName("[Normal] webhook - verifies signature and delegates to PaymentTransactionService")
    void webhook_whenSignatureValidOrInvalid_shouldHandleCleanly() throws Exception {
        // Arrange
        JsonNode node = objectMapper.readTree("{\"code\":\"00\"}");
        when(payosClient.verifyWebhook(node)).thenReturn(false).thenReturn(true);
        when(transactionService.completeWebhook(node)).thenReturn(true);

        // Act & Assert
        assertFalse(service.webhook(node));
        assertTrue(service.webhook(node));
        verify(transactionService, times(1)).completeWebhook(node);
    }

    @Test
    @DisplayName("[Normal] checkout - reuses live pending link with same discount without calling PayOS")
    void checkout_whenLivePendingWithSameDiscountExists_shouldReuseLink() {
        // Arrange
        Course course = Course.builder()
                .courseId(10L).title("Java").price(new BigDecimal("200000")).isPublished(true).build();
        Payment reusable = Payment.builder()
                .paymentId(1L).orderCode("ORD-REUSE").status(Payment.PENDING)
                .title("Java").amount(new BigDecimal("200000")).discountAmount(BigDecimal.ZERO)
                .checkoutUrl("https://pay.os/reuse").qrCodeUrl("qr-reuse")
                .expiresAt(Instant.now().plusSeconds(900)).build();

        when(courseRepository.findDetail(10L)).thenReturn(Optional.of(course));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(10L, 100L, "ACTIVE")).thenReturn(false);
        when(paymentRepository.findByUserUserIdAndTypeAndRefIdAndStatusOrderByPaymentIdDesc(
                100L, Payment.COURSE, 10L, Payment.PENDING)).thenReturn(List.of(reusable));

        // Act
        PaymentResponses.Checkout res = service.checkout(100L, 10L, null, null);

        // Assert
        assertEquals("ORD-REUSE", res.orderCode());
        assertEquals("https://pay.os/reuse", res.paymentUrl());
        verifyNoInteractions(payosClient);

        // Existing pending with different discount -> cancels old pending and creates new PayOS link
        Payment oldPending = Payment.builder()
                .paymentId(2L).orderCode("ORD-OLD").payosOrderCode(222L).status(Payment.PENDING)
                .discount(Discount.builder().discountId(99L).build())
                .discountAmount(new BigDecimal("10000")).expiresAt(Instant.now().plusSeconds(600)).build();
        Payment newPending = Payment.builder().paymentId(3L).orderCode("ORD-NEW").payosOrderCode(333L).build();
        when(paymentRepository.findByUserUserIdAndTypeAndRefIdAndStatusOrderByPaymentIdDesc(
                100L, Payment.COURSE, 10L, Payment.PENDING)).thenReturn(List.of(oldPending));
        when(transactionService.createPending(eq(100L), anyString(), eq(Payment.COURSE), eq(10L),
                eq("Java"), eq(new BigDecimal("200000")), eq(BigDecimal.ZERO), isNull(), any())).thenReturn(newPending);
        when(payosClient.create(eq(333L), eq(200000), anyString(), any()))
                .thenReturn(new PayosClient.Link("https://pay.os/new", "qr-new", "link-2"));

        PaymentResponses.Checkout resNew = service.checkout(100L, 10L, null, null);
        assertTrue(resNew.orderCode().startsWith("COURSE-10-USER100-"));
        verify(transactionService).cancel(100L, "ORD-OLD");
    }

    @Test
    @DisplayName("[Abnormal] checkout - rejects free course, free plan, amount < 2000 VND, and marks failed on PayOS error")
    void checkout_whenFreeOrBelowMinOrProviderFails_shouldThrowAndMarkFailed() {
        // Free course
        Course freeCourse = Course.builder().courseId(1L).price(BigDecimal.ZERO).isPublished(true).build();
        when(courseRepository.findDetail(1L)).thenReturn(Optional.of(freeCourse));
        assertThrows(BaseException.class, () -> service.checkout(100L, 1L, null, null));

        // Free plan
        SubscriptionPlan freePlan = SubscriptionPlan.builder().planId(2L).price(BigDecimal.ZERO).isActive(true).build();
        when(planRepository.findByPlanIdAndIsActiveTrueAndDeletedAtIsNull(2L)).thenReturn(Optional.of(freePlan));
        assertThrows(ResourceConflictException.class, () -> service.checkout(100L, null, 2L, null));

        // Final price < 2000 after discount
        Course paidCourse = Course.builder().courseId(10L).title("Java").price(new BigDecimal("10000")).isPublished(true).build();
        Discount bigDiscount = Discount.builder()
                .discountId(5L).code("BIG90").discountType("FIXED").value(new BigDecimal("9000"))
                .isActive(true).usedCount(0).usageLimit(10).appliesTo("ALL").accessType("PUBLIC").build();
        when(courseRepository.findDetail(10L)).thenReturn(Optional.of(paidCourse));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(10L, 100L, "ACTIVE")).thenReturn(false);
        when(paymentRepository.findByUserUserIdAndTypeAndRefIdAndStatusOrderByPaymentIdDesc(
                100L, Payment.COURSE, 10L, Payment.PENDING)).thenReturn(List.of());
        when(discountRepository.findByCodeIgnoreCaseAndDeletedAtIsNull("BIG90")).thenReturn(Optional.of(bigDiscount));
        when(userDiscountRepository.existsByUserUserIdAndDiscountDiscountIdAndIsUsedTrue(100L, 5L)).thenReturn(false);
        assertThrows(ResourceConflictException.class, () -> service.checkout(100L, 10L, null, "BIG90"));

        // PayOS provider throws -> markCheckoutFailed
        Payment pending = Payment.builder().paymentId(88L).orderCode("ORD-FAIL").payosOrderCode(888L).build();
        when(transactionService.createPending(eq(100L), anyString(), eq(Payment.COURSE), eq(10L),
                eq("Java"), eq(new BigDecimal("10000")), eq(BigDecimal.ZERO), isNull(), any())).thenReturn(pending);
        when(payosClient.create(eq(888L), eq(10000), anyString(), any())).thenThrow(new RuntimeException("timeout"));
        assertThrows(BaseException.class, () -> service.checkout(100L, 10L, null, null));
        verify(transactionService, times(1)).markCheckoutFailed(anyString());
    }

    @Test
    @DisplayName("[Normal] validateDiscount - calculates percent discount and returns invalid reason when expired")
    void validateDiscount_whenValidOrExpired_shouldReturnExpectedDiscountState() {
        // Valid percent discount
        Course course = Course.builder().courseId(10L).price(new BigDecimal("100000")).isPublished(true).build();
        Discount valid = Discount.builder()
                .discountId(5L).code("SAVE20").discountType("PERCENT").percent(new BigDecimal("20"))
                .maxDiscountAmount(new BigDecimal("15000")).isActive(true).usedCount(0).usageLimit(10)
                .appliesTo("COURSE").accessType("PUBLIC").expiresAt(Instant.now().plusSeconds(3600)).build();

        when(courseRepository.findDetail(10L)).thenReturn(Optional.of(course));
        when(discountRepository.findByCodeIgnoreCaseAndDeletedAtIsNull("SAVE20")).thenReturn(Optional.of(valid));
        when(userDiscountRepository.existsByUserUserIdAndDiscountDiscountIdAndIsUsedTrue(100L, 5L)).thenReturn(false);

        PaymentResponses.Discount ok = service.validateDiscount(100L, "SAVE20", 10L, null);
        assertTrue(ok.valid());
        assertEquals(new BigDecimal("15000"), ok.discountAmount());
        assertEquals(new BigDecimal("85000"), ok.finalPrice());

        // Expired discount
        Discount expired = Discount.builder()
                .discountId(6L).code("OLD").discountType("PERCENT").percent(BigDecimal.TEN)
                .isActive(true).expiresAt(Instant.now().minusSeconds(60)).build();
        when(discountRepository.findByCodeIgnoreCaseAndDeletedAtIsNull("OLD")).thenReturn(Optional.of(expired));
        PaymentResponses.Discount bad = service.validateDiscount(100L, "OLD", 10L, null);
        assertFalse(bad.valid());
        assertEquals("Discount is expired", bad.reason());

        // Inactive & wrong appliesTo & usage limit reached
        Discount inactive = Discount.builder().discountId(7L).code("OFF").isActive(false).build();
        when(discountRepository.findByCodeIgnoreCaseAndDeletedAtIsNull("OFF")).thenReturn(Optional.of(inactive));
        assertFalse(service.validateDiscount(100L, "OFF", 10L, null).valid());

        Discount planOnly = Discount.builder().discountId(8L).code("PLAN").discountType("PERCENT")
                .percent(BigDecimal.TEN).isActive(true).appliesTo("SUBSCRIPTION").build();
        when(discountRepository.findByCodeIgnoreCaseAndDeletedAtIsNull("PLAN")).thenReturn(Optional.of(planOnly));
        assertFalse(service.validateDiscount(100L, "PLAN", 10L, null).valid());

        Discount maxed = Discount.builder().discountId(9L).code("MAX").discountType("PERCENT")
                .percent(BigDecimal.TEN).isActive(true).appliesTo("ALL").usageLimit(5).usedCount(5).build();
        when(discountRepository.findByCodeIgnoreCaseAndDeletedAtIsNull("MAX")).thenReturn(Optional.of(maxed));
        assertFalse(service.validateDiscount(100L, "MAX", 10L, null).valid());
    }

    @Test
    @DisplayName("[Normal] status - reconciles PENDING payment with PayOS PAID response")
    void status_whenPendingAndPayosReportsPaid_shouldReconcilePaid() {
        // Arrange
        PaymentRepository.StatusRow pendingRow = mock(PaymentRepository.StatusRow.class);
        when(pendingRow.getStatus()).thenReturn(Payment.PENDING);
        when(pendingRow.getPayosOrderCode()).thenReturn(555L);
        when(pendingRow.getExpiresAt()).thenReturn(Instant.now().plusSeconds(600));

        PaymentRepository.StatusRow paidRow = mock(PaymentRepository.StatusRow.class);
        when(paidRow.getStatus()).thenReturn(Payment.SUCCEEDED);
        when(paidRow.getPaidAt()).thenReturn(Instant.now());
        when(paidRow.getExpiresAt()).thenReturn(Instant.now().plusSeconds(600));

        when(paymentRepository.findStatus("ORD-555", 100L)).thenReturn(Optional.of(pendingRow)).thenReturn(Optional.of(paidRow));
        when(payosClient.fetch(555L)).thenReturn(new PayosClient.RemotePayment("PAID", 100000L, "{}"));
        when(transactionService.reconcilePaid("ORD-555", 100000L, "{}")).thenReturn(true);

        // Act
        PaymentResponses.PaymentState state = service.status(100L, "ORD-555");

        // Assert
        assertEquals(Payment.SUCCEEDED, state.status());
        verify(transactionService, times(1)).reconcilePaid("ORD-555", 100000L, "{}");
    }

    @Test
    @DisplayName("[Abnormal] checkout - rejects when both courseId and planId are provided or discount expired")
    void checkout_whenBothCourseAndPlanOrExpiredDiscount_shouldThrow() {
        assertThrows(BadRequestException.class, () -> service.checkout(100L, 10L, 2L, null));

        Course course = Course.builder()
                .courseId(10L).title("Java").price(new BigDecimal("200000")).isPublished(true).build();
        Discount expired = Discount.builder()
                .discountId(5L).code("OLD10").discountType("PERCENT").percent(BigDecimal.TEN)
                .isActive(true).expiresAt(Instant.now().minusSeconds(60)).build();

        when(courseRepository.findDetail(10L)).thenReturn(Optional.of(course));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(10L, 100L, "ACTIVE")).thenReturn(false);
        when(paymentRepository.findByUserUserIdAndTypeAndRefIdAndStatusOrderByPaymentIdDesc(
                100L, Payment.COURSE, 10L, Payment.PENDING)).thenReturn(List.of());
        when(discountRepository.findByCodeIgnoreCaseAndDeletedAtIsNull("OLD10")).thenReturn(Optional.of(expired));

        assertThrows(BaseException.class, () -> service.checkout(100L, 10L, null, "OLD10"));
    }
}
