-- Tables of car-agent-app on PostgreSQL, generated from the definitions of its car-ingest script.
-- For tests only: without NOT NULL, checks, foreign keys and the indexes of the current rows; the control columns have defaults.

CREATE TABLE gold.car_agent_app_status_cadastro (codigo VARCHAR(2),
    descricao TEXT, PRIMARY KEY (codigo));

CREATE TABLE gold.car_agent_app_tipo_imovel (codigo VARCHAR(3),
    descricao TEXT, PRIMARY KEY (codigo));

CREATE TABLE gold.car_agent_app_condicao (id SMALLSERIAL,
    descricao TEXT, PRIMARY KEY (id));
CREATE UNIQUE INDEX t_car_ag_condicao_uq ON gold.car_agent_app_condicao (descricao);

CREATE TABLE gold.car_agent_app_camada (codigo TEXT,
    nome TEXT,
    ordem SMALLINT, PRIMARY KEY (codigo));

CREATE TABLE gold.car_agent_app_tema (codigo TEXT,
    nome TEXT,
    camada TEXT,
    agregado BOOLEAN DEFAULT false, PRIMARY KEY (codigo));

CREATE TABLE gold.car_agent_app_municipio (cod_ibge SERIAL,
    nome TEXT,
    uf VARCHAR(2),
    geom geometry(MULTIPOLYGON,4674), PRIMARY KEY (cod_ibge));
CREATE INDEX t_car_ag_municipio_idx_municipio_uf ON gold.car_agent_app_municipio (uf);
CREATE INDEX t_car_ag_municipio_geom ON gold.car_agent_app_municipio USING gist (geom);

CREATE TABLE gold.car_agent_app_carga (id BIGSERIAL,
    uf VARCHAR(2),
    camada TEXT,
    data_publicacao DATE,
    sha256 VARCHAR(64),
    bytes BIGINT,
    feicoes INTEGER,
    novas_versoes INTEGER,
    sem_mudanca INTEGER,
    removidos INTEGER,
    geometrias_corrigidas INTEGER,
    status TEXT DEFAULT 'carregando',
    iniciada_em TIMESTAMP WITH TIME ZONE DEFAULT now(),
    concluida_em TIMESTAMP WITH TIME ZONE, PRIMARY KEY (id));
CREATE UNIQUE INDEX t_car_ag_carga_uq ON gold.car_agent_app_carga (uf, camada, data_publicacao);

CREATE TABLE gold.car_agent_app_imovel (id BIGSERIAL,
    cod_imovel VARCHAR(43),
    uf VARCHAR(2) GENERATED ALWAYS AS (left(cod_imovel, 2)) STORED,
    cod_municipio INTEGER GENERATED ALWAYS AS (substr(cod_imovel, 4, 7)::integer) STORED,
    primeira_carga_id BIGINT,
    removido_em DATE, PRIMARY KEY (id));
CREATE INDEX t_car_ag_imovel_idx_imovel_municipio ON gold.car_agent_app_imovel (cod_municipio);
CREATE INDEX t_car_ag_imovel_idx_imovel_uf ON gold.car_agent_app_imovel (uf);
CREATE UNIQUE INDEX t_car_ag_imovel_uq ON gold.car_agent_app_imovel (cod_imovel);

CREATE TABLE gold.car_agent_app_imovel_geometria (id BIGSERIAL,
    imovel_id BIGINT,
    geom_hash VARCHAR(32),
    geom geometry(MULTIPOLYGON,4674),
    area_calc_ha NUMERIC(16, 4),
    carga_id BIGINT, PRIMARY KEY (id));
CREATE UNIQUE INDEX t_car_ag_imovel_geometria_uq ON gold.car_agent_app_imovel_geometria (imovel_id, geom_hash);
CREATE INDEX t_car_ag_imovel_geometria_geom ON gold.car_agent_app_imovel_geometria USING gist (geom);

CREATE TABLE gold.car_agent_app_imovel_versao (id BIGSERIAL,
    imovel_id BIGINT,
    cod_imovel VARCHAR(43),
    valido_de DATE,
    valido_ate DATE,
    ind_status VARCHAR(2),
    ind_tipo VARCHAR(3),
    condicao_id SMALLINT,
    municipio_sicar TEXT,
    mod_fiscal NUMERIC(14, 4),
    num_area NUMERIC(16, 4),
    dat_criacao DATE,
    dat_atualizacao DATE,
    geometria_id BIGINT,
    hash VARCHAR(32),
    carga_id BIGINT, PRIMARY KEY (id));
CREATE INDEX t_car_ag_imovel_versao_idx_imovel_versao_cod ON gold.car_agent_app_imovel_versao (cod_imovel, valido_de);
CREATE INDEX t_car_ag_imovel_versao_idx_imovel_versao_status ON gold.car_agent_app_imovel_versao (ind_status);
CREATE UNIQUE INDEX t_car_ag_imovel_versao_uq ON gold.car_agent_app_imovel_versao (imovel_id, valido_de);

CREATE TABLE gold.car_agent_app_feicao (id BIGSERIAL,
    camada TEXT,
    imovel_id BIGINT,
    cod_imovel VARCHAR(43),
    uf VARCHAR(2) GENERATED ALWAYS AS (left(cod_imovel, 2)) STORED,
    cod_tema TEXT,
    num_area NUMERIC(16, 4),
    geom geometry(MULTIPOLYGON,4674),
    conjunto_hash VARCHAR(32),
    valido_de DATE,
    valido_ate DATE,
    carga_id BIGINT, PRIMARY KEY (id));
CREATE INDEX t_car_ag_feicao_idx_feicao_cod_imovel ON gold.car_agent_app_feicao (cod_imovel);
CREATE INDEX t_car_ag_feicao_idx_feicao_imovel_camada ON gold.car_agent_app_feicao (imovel_id, camada);
CREATE INDEX t_car_ag_feicao_idx_feicao_camada_uf ON gold.car_agent_app_feicao (camada, uf);
CREATE INDEX t_car_ag_feicao_idx_feicao_tema ON gold.car_agent_app_feicao (cod_tema);
CREATE INDEX t_car_ag_feicao_geom ON gold.car_agent_app_feicao USING gist (geom);

CREATE TABLE gold.car_agent_app_descartado (id BIGSERIAL,
    carga_id BIGINT,
    uf VARCHAR(2),
    camada TEXT,
    cod_imovel TEXT,
    motivo TEXT,
    detalhe TEXT,
    atributos TEXT,
    geom geometry(MULTIPOLYGON,4674),
    criado_em TIMESTAMP WITH TIME ZONE DEFAULT now(), PRIMARY KEY (id));
CREATE INDEX t_car_ag_descartado_idx_descartado_carga ON gold.car_agent_app_descartado (carga_id);
CREATE INDEX t_car_ag_descartado_idx_descartado_cod ON gold.car_agent_app_descartado (cod_imovel);
CREATE INDEX t_car_ag_descartado_geom ON gold.car_agent_app_descartado USING gist (geom);
