package com.hebao.claim;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "system_setting")
public class SystemSetting {

    @Id
    @JdbcTypeCode(SqlTypes.TINYINT)
    private Integer id;

    @Column(name = "buyer_name", nullable = false)
    private String buyerName;

    @Column(name = "company_name", nullable = false)
    private String companyName;

    @Column(name = "buyer_tax_no", nullable = false)
    private String buyerTaxNo;

    public String getBuyerName() {
        return buyerName;
    }

    public String getCompanyName() {
        return companyName;
    }

    public String getBuyerTaxNo() {
        return buyerTaxNo;
    }

    public void update(String companyName, String buyerName, String buyerTaxNo) {
        this.companyName = companyName;
        this.buyerName = buyerName;
        this.buyerTaxNo = buyerTaxNo;
    }
}
