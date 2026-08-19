package vn.softdreams.materialmatchingservice.domain;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.UUID;
import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.Id;
import javax.persistence.Table;

/**
 * Alias dictionary (material-goods-matching-plan.md muc 8.4) - table lives in the same physical
 * SQL Server DB as MaterialGoods, created via BE's dbchangelog/table/ process, but is owned and
 * queried only by Material Matching Service through its own routed datasource.
 */
@Entity
@Table(name = "MaterialAlias")
public class MaterialAlias implements Serializable {

    @Id
    @Column(name = "ID")
    private UUID id;

    @Column(name = "CompanyID")
    private UUID companyId;

    @Column(name = "Alias")
    private String alias;

    @Column(name = "CanonicalValue")
    private String canonicalValue;

    @Column(name = "AliasType")
    private String aliasType;

    @Column(name = "Confidence")
    private Double confidence;

    @Column(name = "Source")
    private String source;

    @Column(name = "CreatedDate")
    private LocalDateTime createdDate;

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public UUID getCompanyId() {
        return companyId;
    }

    public void setCompanyId(UUID companyId) {
        this.companyId = companyId;
    }

    public String getAlias() {
        return alias;
    }

    public void setAlias(String alias) {
        this.alias = alias;
    }

    public String getCanonicalValue() {
        return canonicalValue;
    }

    public void setCanonicalValue(String canonicalValue) {
        this.canonicalValue = canonicalValue;
    }

    public String getAliasType() {
        return aliasType;
    }

    public void setAliasType(String aliasType) {
        this.aliasType = aliasType;
    }

    public Double getConfidence() {
        return confidence;
    }

    public void setConfidence(Double confidence) {
        this.confidence = confidence;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public LocalDateTime getCreatedDate() {
        return createdDate;
    }

    public void setCreatedDate(LocalDateTime createdDate) {
        this.createdDate = createdDate;
    }
}
