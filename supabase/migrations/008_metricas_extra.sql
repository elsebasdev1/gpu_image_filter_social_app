-- 008: tiempos adicionales que reporta el servicio GPU (conversiones u8<->f32 y codificación del resultado)
-- y los kernels lanzados, para correlacionar con los registros del servicio.
alter table public.gpu_metrics
  add column if not exists aux_ms    double precision check (aux_ms >= 0),
  add column if not exists encode_ms double precision check (encode_ms >= 0),
  add column if not exists kernels   text;   -- lista separada por comas, p. ej. rgb_a_planos,convolucionGPU,planos_a_rgb
