package com.ko.footballupdater.services;

import com.ko.footballupdater.configuration.ImageGeneratorProperties;
import com.ko.footballupdater.configuration.MailerProperties;
import com.ko.footballupdater.models.DraftStatus;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.utils.DateTimeHelper;
import com.ko.footballupdater.utils.PostHelper;
import jakarta.activation.FileDataSource;
import lombok.extern.slf4j.Slf4j;
import org.simplejavamail.api.email.AttachmentResource;
import org.simplejavamail.api.email.Email;
import org.simplejavamail.api.email.EmailPopulatingBuilder;
import org.simplejavamail.api.mailer.Mailer;
import org.simplejavamail.api.mailer.config.TransportStrategy;
import org.simplejavamail.email.EmailBuilder;
import org.simplejavamail.mailer.MailerBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Slf4j
@Service
public class EmailService {

    @Autowired
    private MailerProperties mailerProperties;

    @Autowired
    private ImageGeneratorProperties imageGeneratorProperties;

    @Autowired
    private ReviewLinkService reviewLinkService;

    @Autowired
    private DiscordNotificationService discordNotificationService;

    public boolean sendEmailUpdate(List<Post> posts){
        // Check config for email enabled status
        if (!mailerProperties.isEnabled()) {
            return false;
        }

        // Initialise email builder
        EmailPopulatingBuilder emailBuilder = EmailBuilder.startingBlank()
                .from(mailerProperties.getFrom().getName(), mailerProperties.getFrom().getAddress())
                .to(mailerProperties.getTo().getName(), mailerProperties.getTo().getAddress())
                .withSubject(mailerProperties.getSubject());

        List<AttachmentResource> attachments = new ArrayList<>();
        // Create email body
        StringBuilder emailContent = new StringBuilder();
        // Review links are single-use, so when Discord is on it carries them and the email doesn't issue its own
        boolean reviewLinksEnabled = reviewLinkService.isEnabled() && !discordNotificationService.isActive();
        if (reviewLinksEnabled && posts.stream().anyMatch(this::isPendingReview)) {
            emailContent.append("Drafts are ready for review. Tap a link to approve or reject it from your phone, ")
                    .append("or open the full queue: ").append(reviewLinkService.reviewQueueUrl()).append("\n\n");
        }
        for (Post postHolder : posts) {
            if (postHolder.getPlayer() == null || postHolder.getPlayerMatchPerformanceStats() == null) {
                // Summary drafts have no player or match of their own
                emailContent.append("############Summary post############\n\n");
                if (postHolder.getLlmReason() != null) {
                    emailContent.append(postHolder.getLlmReason()).append("\n");
                }
            } else {
                emailContent.append("############").append(postHolder.getPlayer().getName()).append(" - ").append(postHolder.getPlayerMatchPerformanceStats().getDataSourceSiteName().toString()).append(" - ").append(DateTimeHelper.getDateAsFormattedString(postHolder.getPlayerMatchPerformanceStats().getMatch().getDate())).append("############\n\n");
            }
//            emailContent.append(postHolder.getCaption()).append("\n\n");
//            if (!postHolder.getImagesUrls().isEmpty()) {
//                emailContent.append("Stat image(s)\n").append(PostHelper.generateS3UrlList(postHolder)).append("\n");
//            }
//            emailContent.append("Google image search links\n").append(postHolder.getImageSearchUrls()).append("\n\n\n");
            // Signed, single-use review link. The nonce it sets on the post is saved by the caller with the post
            if (reviewLinksEnabled && isPendingReview(postHolder)) {
                String reviewLink = reviewLinkService.issueLink(postHolder);
                if (reviewLink != null) {
                    emailContent.append("Review: ").append(reviewLink).append("\n");
                }
            }
            emailContent.append("\n\n\n");

            // Add images to attachment - config driven
            if (mailerProperties.isAttachImages()) {
                if (!postHolder.getImagesFileNames().isEmpty()) {
                    for (String fileName : postHolder.getImagesFileNames()) {
                        attachments.add(new AttachmentResource(fileName, new FileDataSource(imageGeneratorProperties.getOutputPath() + fileName)));
                    }
                }
            }
        }
        // Add caption, attachments
        emailBuilder = emailBuilder.withPlainText(emailContent.toString());
        emailBuilder = emailBuilder.withAttachments(attachments);

        // Send email
        try {
            log.info("Attempting to send email");
            Email email = emailBuilder.buildEmail();

            Mailer mailer = MailerBuilder
                    .withSMTPServer("smtp.gmail.com", 587, mailerProperties.getFrom().getAddress(), mailerProperties.getFrom().getPassword())
                    .withTransportStrategy(TransportStrategy.SMTP_TLS)
                    .withSessionTimeout(10 * 1000)
                    .clearEmailValidator()
                    .buildMailer();

            mailer.validate(email);
            mailer.sendMail(email);
        } catch (Exception ex) {
            log.warn("Sending email failed with " + ex);
            return false;
        }
        log.info("Sending email was successful");
        return true;
    }

    private boolean isPendingReview(Post post) {
        return DraftStatus.PENDING_REVIEW.equals(post.getDraftStatus()) && !post.isPostedStatus();
    }
}
