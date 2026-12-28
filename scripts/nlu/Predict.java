import io.staffos.agent.nlq.NluPredictor.Language;
import io.staffos.app.intelligence.LocalIntentModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;

/** 对仓库外语料逐行推理。第二列只留给独立评分，不传给模型。 */
public final class Predict {
    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            throw new IllegalArgumentException("依次指定模型、输入及新的预测文件");
        }
        var model = LocalIntentModel.load(Path.of(args[0]));
        try (var reader = Files.newBufferedReader(Path.of(args[1]));
                var writer = Files.newBufferedWriter(Path.of(args[2]), StandardOpenOption.CREATE_NEW)) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] fields = line.split("\t", -1);
                if (fields.length != 3) {
                    throw new IllegalArgumentException("输入格式应为语言、标注和原文三列");
                }
                Language language = Language.valueOf(fields[0].toUpperCase(Locale.ROOT));
                var prediction = model.predict(fields[2], language, System.nanoTime() + 250_000_000L);
                writer.write(prediction.best().name() + "\t" + prediction.scores().get(prediction.best())
                        + "\t" + prediction.gap() + "\t" + prediction.confident() + "\n");
            }
        }
    }
}
