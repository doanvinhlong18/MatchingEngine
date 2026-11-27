package vn.softdreams.materialmatchingservice.habit;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "material-matching.habit")
public class HabitProperties {
    private boolean workerEnabled;
    private boolean shadowEnabled;
    private boolean serveEnabled;
    private boolean feedbackSourceBe;
    private double userMaxBoost = 0.03;
    private double companyMaxBoost = 0.01;
    private double maximumGap = 0.05;

    public boolean isWorkerEnabled() { return workerEnabled; }
    public void setWorkerEnabled(boolean workerEnabled) { this.workerEnabled = workerEnabled; }
    public boolean isShadowEnabled() { return shadowEnabled; }
    public void setShadowEnabled(boolean shadowEnabled) { this.shadowEnabled = shadowEnabled; }
    public boolean isServeEnabled() { return serveEnabled; }
    public void setServeEnabled(boolean serveEnabled) { this.serveEnabled = serveEnabled; }
    public boolean isFeedbackSourceBe() { return feedbackSourceBe; }
    public void setFeedbackSourceBe(boolean feedbackSourceBe) { this.feedbackSourceBe = feedbackSourceBe; }
    public double getUserMaxBoost() { return userMaxBoost; }
    public void setUserMaxBoost(double userMaxBoost) { this.userMaxBoost = userMaxBoost; }
    public double getCompanyMaxBoost() { return companyMaxBoost; }
    public void setCompanyMaxBoost(double companyMaxBoost) { this.companyMaxBoost = companyMaxBoost; }
    public double getMaximumGap() { return maximumGap; }
    public void setMaximumGap(double maximumGap) { this.maximumGap = maximumGap; }
}
