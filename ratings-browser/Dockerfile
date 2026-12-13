FROM mcr.microsoft.com/playwright:v1.58.2-noble

ENV NODE_ENV=production HOST=0.0.0.0 PORT=8787
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --ignore-scripts --omit=dev --no-audit --no-fund
COPY src ./src
USER pwuser
EXPOSE 8787
CMD ["node", "src/main.js"]
