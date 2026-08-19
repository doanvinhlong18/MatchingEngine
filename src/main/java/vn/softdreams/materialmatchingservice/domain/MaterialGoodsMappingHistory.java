package vn.softdreams.materialmatchingservice.domain;

import core.eb.model.dto.MaterialGoodsDTO;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;
import javax.persistence.Column;
import javax.persistence.ColumnResult;
import javax.persistence.ConstructorResult;
import javax.persistence.Entity;
import javax.persistence.Id;
import javax.persistence.SqlResultSetMapping;
import javax.persistence.SqlResultSetMappings;
import javax.persistence.Table;
import vn.softdreams.materialmatchingservice.domain.MaterialGoodsCandidateRow;

/**
 * Feedback log (material-goods-matching-plan.md muc 8.2) - table lives in the same physical
 * SQL Server DB as MaterialGoods, created via BE's dbchangelog/table/ process, but is owned
 * and queried only by Material Matching Service through its own routed datasource.
 *
 * <p>Also hosts the @SqlResultSetMapping definitions used by MaterialGoodsCandidateRepository's
 * native queries against MaterialGoods/Unit/MaterialGoodsConvertUnit (mirrors how core-model.jar's
 * own MaterialGoods entity hosts ~20 unrelated @SqlResultSetMappings for BE's native queries -
 * JPA requires these live on a scanned @Entity, not a plain repository class). Both mappings use
 * @ConstructorResult so Hibernate builds the target DTO directly (typed per-column, including the
 * uniqueidentifier -> UUID conversion) instead of hand-mapping an Object[] in Java.
 *
 * <p>MaterialGoodsUnitRowMapping's column order/types are the CONFIRMED real parameter order of
 * MaterialGoodsDTO's matching 13-arg constructor (verified via javap bytecode LocalVariableTable/
 * MethodParameters, not guessed - getting this wrong would silently swap field values e.g.
 * revenueAccount/expenseAccount): id, materialGoodsCode, materialGoodsName, materialGoodsType,
 * unitID, unitName, convertRate, isMainUnit, formula, repositoryID, reponsitoryAccount,
 * revenueAccount, expenseAccount.
 */
@Entity
@Table(name = "MaterialGoodsMappingHistory")
@SqlResultSetMappings(
    {
        @SqlResultSetMapping(
            name = "MaterialGoodsCandidatePoolMapping",
            classes = @ConstructorResult(
                targetClass = MaterialGoodsCandidateRow.class,
                columns = {
                    @ColumnResult(name = "ID", type = UUID.class),
                    @ColumnResult(name = "MaterialGoodsCode", type = String.class),
                    @ColumnResult(name = "MaterialGoodsName", type = String.class),
                }
            )
        ),
        @SqlResultSetMapping(
            name = "MaterialGoodsUnitRowMapping",
            classes = @ConstructorResult(
                targetClass = MaterialGoodsDTO.class,
                columns = {
                    @ColumnResult(name = "ID", type = UUID.class),
                    @ColumnResult(name = "MaterialGoodsCode", type = String.class),
                    @ColumnResult(name = "MaterialGoodsName", type = String.class),
                    @ColumnResult(name = "MaterialGoodsType", type = Integer.class),
                    @ColumnResult(name = "UnitID", type = UUID.class),
                    @ColumnResult(name = "UnitName", type = String.class),
                    @ColumnResult(name = "ConvertRate", type = BigDecimal.class),
                    @ColumnResult(name = "IsMainUnit", type = Boolean.class),
                    @ColumnResult(name = "Formula", type = String.class),
                    @ColumnResult(name = "RepositoryID", type = UUID.class),
                    @ColumnResult(name = "ReponsitoryAccount", type = String.class),
                    @ColumnResult(name = "RevenueAccount", type = String.class),
                    @ColumnResult(name = "ExpenseAccount", type = String.class),
                }
            )
        ),
    }
)
public class MaterialGoodsMappingHistory implements Serializable {

    @Id
    @Column(name = "ID")
    private UUID id;

    @Column(name = "CompanyID")
    private UUID companyId;

    @Column(name = "UserID")
    private String userId;

    @Column(name = "PartnerTaxCode")
    private String partnerTaxCode;

    @Column(name = "InvoiceID")
    private String invoiceId;

    @Column(name = "ExternalItemID")
    private String externalItemId;

    @Column(name = "RawInput")
    private String rawInput;

    @Column(name = "NormalizedInput")
    private String normalizedInput;

    @Column(name = "MaterialGoodsID")
    private UUID materialGoodsId;

    @Column(name = "SelectedRank")
    private Integer selectedRank;

    @Column(name = "WasTop1")
    private Boolean wasTop1;

    @Column(name = "WasAutoMatched")
    private Boolean wasAutoMatched;

    @Column(name = "RetrievalScore")
    private Double retrievalScore;

    @Column(name = "SemanticScore")
    private Double semanticScore;

    @Column(name = "LexicalScore")
    private Double lexicalScore;

    @Column(name = "HabitScore")
    private Double habitScore;

    @Column(name = "FinalScore")
    private Double finalScore;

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

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getPartnerTaxCode() {
        return partnerTaxCode;
    }

    public void setPartnerTaxCode(String partnerTaxCode) {
        this.partnerTaxCode = partnerTaxCode;
    }

    public String getInvoiceId() {
        return invoiceId;
    }

    public void setInvoiceId(String invoiceId) {
        this.invoiceId = invoiceId;
    }

    public String getExternalItemId() {
        return externalItemId;
    }

    public void setExternalItemId(String externalItemId) {
        this.externalItemId = externalItemId;
    }

    public String getRawInput() {
        return rawInput;
    }

    public void setRawInput(String rawInput) {
        this.rawInput = rawInput;
    }

    public String getNormalizedInput() {
        return normalizedInput;
    }

    public void setNormalizedInput(String normalizedInput) {
        this.normalizedInput = normalizedInput;
    }

    public UUID getMaterialGoodsId() {
        return materialGoodsId;
    }

    public void setMaterialGoodsId(UUID materialGoodsId) {
        this.materialGoodsId = materialGoodsId;
    }

    public Integer getSelectedRank() {
        return selectedRank;
    }

    public void setSelectedRank(Integer selectedRank) {
        this.selectedRank = selectedRank;
    }

    public Boolean getWasTop1() {
        return wasTop1;
    }

    public void setWasTop1(Boolean wasTop1) {
        this.wasTop1 = wasTop1;
    }

    public Boolean getWasAutoMatched() {
        return wasAutoMatched;
    }

    public void setWasAutoMatched(Boolean wasAutoMatched) {
        this.wasAutoMatched = wasAutoMatched;
    }

    public Double getRetrievalScore() {
        return retrievalScore;
    }

    public void setRetrievalScore(Double retrievalScore) {
        this.retrievalScore = retrievalScore;
    }

    public Double getSemanticScore() {
        return semanticScore;
    }

    public void setSemanticScore(Double semanticScore) {
        this.semanticScore = semanticScore;
    }

    public Double getLexicalScore() {
        return lexicalScore;
    }

    public void setLexicalScore(Double lexicalScore) {
        this.lexicalScore = lexicalScore;
    }

    public Double getHabitScore() {
        return habitScore;
    }

    public void setHabitScore(Double habitScore) {
        this.habitScore = habitScore;
    }

    public Double getFinalScore() {
        return finalScore;
    }

    public void setFinalScore(Double finalScore) {
        this.finalScore = finalScore;
    }

    public LocalDateTime getCreatedDate() {
        return createdDate;
    }

    public void setCreatedDate(LocalDateTime createdDate) {
        this.createdDate = createdDate;
    }
}
