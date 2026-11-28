"""Un único proceso uvicorn (un único contexto CUDA), sin --reload."""

import uvicorn

if __name__ == "__main__":
    uvicorn.run("app.main:create_app", factory=True, host="0.0.0.0", port=8000, workers=1, log_level="warning")
