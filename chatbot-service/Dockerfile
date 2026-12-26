FROM python:3.13-slim
WORKDIR /srv
COPY requirements*.txt ./
# Set to 1 to include the AWS SDK for INTENT_PROVIDER=bedrock.
ARG WITH_BEDROCK=0
RUN pip install --no-cache-dir -r requirements.txt \
 && if [ "$WITH_BEDROCK" = "1" ]; then pip install --no-cache-dir -r requirements-bedrock.txt; fi
COPY app app
USER 10001
EXPOSE 8000
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000"]
