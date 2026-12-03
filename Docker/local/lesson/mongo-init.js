const rootPassword = process.env.LESSON_MONGO_ROOT_PASSWORD;
const appPassword = process.env.LESSON_MONGO_PASSWORD;
if (!rootPassword || !appPassword || rootPassword === appPassword) {
  throw new Error('Separate MongoDB admin and application passwords are required');
}

function waitFor(operation, retry, message) {
  for (let attempt = 0; attempt < 40; attempt += 1) {
    try {
      const result = operation();
      if (result) return result;
    } catch (error) {
      if (!retry(error)) throw error;
    }
    sleep(1000);
  }
  throw new Error(message);
}

const mongo = waitFor(
  () => {
    const connection = new Mongo('mongodb://lesson-mongo:27017/?directConnection=true&serverSelectionTimeoutMS=1000');
    connection.getDB('admin').runCommand({ ping: 1 });
    return connection;
  },
  (error) => error.name === 'MongoServerSelectionError' || error.name === 'MongoNetworkError',
  'MongoDB did not start',
);
const admin = mongo.getDB('admin');
admin.auth('lesson_admin', rootPassword);

try {
  admin.runCommand({ replSetGetStatus: 1 });
} catch (error) {
  if (error.codeName !== 'NotYetInitialized') throw error;
  admin.runCommand({
    replSetInitiate: { _id: 'lesson-rs', members: [{ _id: 0, host: 'lesson-mongo:27017' }] },
  });
}

waitFor(() => admin.runCommand({ hello: 1 }).isWritablePrimary, () => false, 'MongoDB did not elect a primary');
const database = mongo.getDB('online_lesson');
const roles = [{ role: 'readWrite', db: 'online_lesson' }];
if (!database.getUser('online_lesson')) {
  database.createUser({ user: 'online_lesson', pwd: appPassword, roles });
}
