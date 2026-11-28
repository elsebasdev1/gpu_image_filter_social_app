"""Errores del servicio con código estable y estado HTTP. Formato de respuesta:
{"error": {"code": "...", "message": "...", "job_id": "..."}}"""


class ErrorServicio(Exception):
    def __init__(self, http: int, codigo: str, mensaje: str, reintentar_s: int | None = None):
        super().__init__(mensaje)
        self.http, self.codigo, self.mensaje, self.reintentar_s = http, codigo, mensaje, reintentar_s
