package com.infinitestack.reports.blocks.brgeo;

import com.infinitestack.reports.engine.block.DataRequirement;

/**
 * The BR Geo tables (published by {@code apps/br-geo-agent-app} in {@code gold}) read by the BR Geo
 * Blocks. Every table is versioned the same way: the current row of a key has {@code valid_to IS NULL}.
 * Bare names go in {@link DataRequirement}s, qualified names in SQL.
 */
public final class BrGeoTables {

    private BrGeoTables() {}

    public static final String SCHEMA = "gold";

    public static final String MUNICIPALITY = "br_geo_agent_app_ibge_municipality";
    public static final String BIOME = "br_geo_agent_app_ibge_biome";
    public static final String EMBARGO = "br_geo_agent_app_ibama_embargo";
    public static final String EMBARGO_DECISION = "br_geo_agent_app_ibama_embargo_decision";
    public static final String DETER_ALERT = "br_geo_agent_app_inpe_deter_alert";
    public static final String PRODES_INCREMENT = "br_geo_agent_app_inpe_prodes_increment";
    public static final String PAM_VALUE = "br_geo_agent_app_ibge_pam_value";
    public static final String PAM_PRODUCT = "br_geo_agent_app_ibge_pam_product";
    public static final String ZARC_RISK = "br_geo_agent_app_zarc_risk";
    public static final String CONAB_PROGRESS = "br_geo_agent_app_conab_crop_progress";
    public static final String ZARC_CULTIVAR = "br_geo_agent_app_zarc_cultivar";
    public static final String PEDOLOGY_UNIT = "br_geo_agent_app_ibge_pedology_unit";
    public static final String PEDOLOGY_POINT = "br_geo_agent_app_ibge_pedology_point";
    public static final String PEDOLOGY_HORIZON = "br_geo_agent_app_ibge_pedology_horizon";
    public static final String PEDOLOGY_ANALYSIS = "br_geo_agent_app_ibge_pedology_analysis";
    public static final String CENSUS_ROUTE = "br_geo_agent_app_census2017_route";
    public static final String CENSUS_CNEFE = "br_geo_agent_app_census2017_cnefe";
    public static final String CONSERVATION_UNIT = "br_geo_agent_app_mma_conservation_unit";
    public static final String INDIGENOUS_LAND = "br_geo_agent_app_funai_indigenous_land";
    public static final String INDIGENOUS_LAND_STUDY = "br_geo_agent_app_funai_indigenous_land_study";
    public static final String QUILOMBOLA_TERRITORY = "br_geo_agent_app_incra_quilombola_territory";
    public static final String RIVER_SEGMENT = "br_geo_agent_app_ana_river_segment";
    /** Control table: one row per source and partition, with the version loaded and when it was checked. */
    public static final String TASK = "br_geo_agent_app_task";

    public static final String Q_MUNICIPALITY = SCHEMA + "." + MUNICIPALITY;
    public static final String Q_BIOME = SCHEMA + "." + BIOME;
    public static final String Q_EMBARGO = SCHEMA + "." + EMBARGO;
    public static final String Q_EMBARGO_DECISION = SCHEMA + "." + EMBARGO_DECISION;
    public static final String Q_DETER_ALERT = SCHEMA + "." + DETER_ALERT;
    public static final String Q_PRODES_INCREMENT = SCHEMA + "." + PRODES_INCREMENT;
    public static final String Q_PAM_VALUE = SCHEMA + "." + PAM_VALUE;
    public static final String Q_PAM_PRODUCT = SCHEMA + "." + PAM_PRODUCT;
    public static final String Q_ZARC_RISK = SCHEMA + "." + ZARC_RISK;
    public static final String Q_CONAB_PROGRESS = SCHEMA + "." + CONAB_PROGRESS;
    public static final String Q_ZARC_CULTIVAR = SCHEMA + "." + ZARC_CULTIVAR;
    public static final String Q_PEDOLOGY_UNIT = SCHEMA + "." + PEDOLOGY_UNIT;
    public static final String Q_PEDOLOGY_POINT = SCHEMA + "." + PEDOLOGY_POINT;
    public static final String Q_PEDOLOGY_HORIZON = SCHEMA + "." + PEDOLOGY_HORIZON;
    public static final String Q_PEDOLOGY_ANALYSIS = SCHEMA + "." + PEDOLOGY_ANALYSIS;
    public static final String Q_CENSUS_ROUTE = SCHEMA + "." + CENSUS_ROUTE;
    public static final String Q_CENSUS_CNEFE = SCHEMA + "." + CENSUS_CNEFE;
    public static final String Q_CONSERVATION_UNIT = SCHEMA + "." + CONSERVATION_UNIT;
    public static final String Q_INDIGENOUS_LAND = SCHEMA + "." + INDIGENOUS_LAND;
    public static final String Q_INDIGENOUS_LAND_STUDY = SCHEMA + "." + INDIGENOUS_LAND_STUDY;
    public static final String Q_QUILOMBOLA_TERRITORY = SCHEMA + "." + QUILOMBOLA_TERRITORY;
    public static final String Q_RIVER_SEGMENT = SCHEMA + "." + RIVER_SEGMENT;
    public static final String Q_TASK = SCHEMA + "." + TASK;

    /** The same SQL with the table names of an Oracle destination: {@code gold.x} is {@code GOLD_X}, in the user's schema. */
    static String oracle(String sql) {
        return sql.replace(SCHEMA + ".br_geo_agent_app_", "GOLD_BR_GEO_AGENT_APP_");
    }

    /** A requirement on one of the BR Geo tables, listing the columns the Block's SQL reads. */
    public static DataRequirement requirement(String table, String... columns) {
        return DataRequirement.table(SCHEMA, table, columns);
    }
}
