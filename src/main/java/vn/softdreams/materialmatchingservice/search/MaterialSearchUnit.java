package vn.softdreams.materialmatchingservice.search;

public class MaterialSearchUnit {
    private String unitId;
    private String unitName;
    private double convertRate;
    private boolean mainUnit;
    private String formula;
    private int orderNumber;

    public MaterialSearchUnit() {}

    public String getUnitId() { return unitId; }
    public void setUnitId(String unitId) { this.unitId = unitId; }
    public String getUnitName() { return unitName; }
    public void setUnitName(String unitName) { this.unitName = unitName; }
    public double getConvertRate() { return convertRate; }
    public void setConvertRate(double convertRate) { this.convertRate = convertRate; }
    public boolean isMainUnit() { return mainUnit; }
    public void setMainUnit(boolean mainUnit) { this.mainUnit = mainUnit; }
    public String getFormula() { return formula; }
    public void setFormula(String formula) { this.formula = formula; }
    public int getOrderNumber() { return orderNumber; }
    public void setOrderNumber(int orderNumber) { this.orderNumber = orderNumber; }
}
