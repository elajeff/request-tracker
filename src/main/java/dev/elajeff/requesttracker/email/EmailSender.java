package dev.elajeff.requesttracker.email;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends the queued emails. Every backend runs it; a row stays locked while it is being sent, so the others
 * skip it. A backend that stops after the mail server accepted an email sends it again later.
 */
@Component
// Account commands start without a web server and shouldn't send mail.
@ConditionalOnWebApplication
@ConditionalOnProperty("spring.mail.host")
public class EmailSender {
    private static final Logger LOG = LoggerFactory.getLogger(EmailSender.class);
    // The waits after the first four failures. The fifth gives the email up.
    private static final List<Duration> RETRY_DELAYS =
            List.of(Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(30), Duration.ofMinutes(120));
    // Ends a run while the mail server is timing out, so the counts still get updated.
    private static final int EMAILS_PER_RUN = 20;

    private final EmailOutbox outbox;
    private final JavaMailSender mail;
    private final TransactionTemplate transactions;
    private final String from;
    private final AtomicInteger queuedEmails;
    private final AtomicInteger failedEmails;

    public EmailSender(EmailOutbox outbox, JavaMailSender mail, TransactionTemplate transactions,
            MeterRegistry meters, @Value("${mail.from:request-tracker@localhost}") String from) {
        this.outbox = outbox;
        this.mail = mail;
        this.transactions = transactions;
        this.from = from;
        this.queuedEmails = meters.gauge("service.emails.queued", new AtomicInteger());
        this.failedEmails = meters.gauge("service.emails.failed", new AtomicInteger());
    }

    @Scheduled(fixedDelayString = "${mail.send-delay:PT10S}", initialDelayString = "${mail.send-delay:PT10S}")
    public void sendDue() {
        for (int i = 0; i < EMAILS_PER_RUN; i++) {
            if (!transactions.execute(status -> sendNext())) break;
        }
        queuedEmails.set(outbox.countQueued());
        failedEmails.set(outbox.countFailed());
    }

    private boolean sendNext() {
        var next = outbox.lockNextDue();
        if (next.isEmpty()) return false;
        QueuedEmail email = next.get();
        var message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(email.recipient());
        message.setSubject(email.subject());
        message.setText(email.body());
        try {
            mail.send(message);
            outbox.delete(email.id());
        } catch (MailException error) {
            LOG.warn("Email {} not sent, attempt {}: {}", email.id(), email.attempts() + 1, error.getMessage());
            if (email.attempts() < RETRY_DELAYS.size()) {
                outbox.retryAfter(email.id(), RETRY_DELAYS.get(email.attempts()));
            } else {
                outbox.giveUp(email.id());
            }
        }
        return true;
    }
}
