-- Catálogo inicial de los 6 filtros/efectos. Idempotente.
insert into public.filters (code, name, description, kind, params_schema, sort_order) values
 ('media',      'Suavizado',  'Media (box blur): promedia cada píxel con sus vecinos.',                     'convolution', '{"mask":{"type":"enum","values":[3,9,21],"default":3,"label":"Intensidad"}}', 1),
 ('nitidez',    'Nitidez',    'Realza bordes con la máscara de enfoque 3x3.',                               'convolution', '{}', 2),
 ('laplaciano', 'Contornos',  'Laplaciano 3x3 (detección de bordes, desplazado a gris medio para verlo).',  'convolution', '{}', 3),
 ('sobel',      'Relieve',    'Gradiente de Sobel: magnitud de dos convoluciones (horizontal y vertical).', 'convolution', '{}', 4),
 ('sepia',      'Vintage',    'Transformación de color por píxel (sepia) con intensidad ajustable.',        'transform',   '{"intensity":{"type":"range","min":0,"max":1,"step":0.1,"default":1,"label":"Intensidad"}}', 5),
 ('ups',        'Efecto UPS', 'Composición institucional: duotono azul/amarillo UPS, viñeta y logo mezclado en GPU.', 'composition', '{"intensity":{"type":"range","min":0,"max":1,"step":0.1,"default":0.8,"label":"Intensidad"}}', 6)
on conflict (code) do update
  set name = excluded.name, description = excluded.description, kind = excluded.kind,
      params_schema = excluded.params_schema, sort_order = excluded.sort_order;
