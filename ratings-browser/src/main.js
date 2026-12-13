import { createRatingsServer } from './server.js';
import { searchRatings } from './browser-search.js';

const port = Number(process.env.PORT || 8787);
const host = process.env.HOST || '127.0.0.1';
const server = createRatingsServer({ search: searchRatings });

server.listen(port, host, () => {
  process.stdout.write(`ratings-browser listening on ${host}:${port}\n`);
});

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => server.close(() => process.exit(0)));
}
