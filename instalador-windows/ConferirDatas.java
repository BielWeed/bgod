// Roda com o Java DO PACOTE na prova do instalador: dia, mes e dinheiro saem em portugues? Sem o modulo jdk.localedata o
// Java reduzido responde em ingles (Mon, January) e o cliente recebe o menu de dias assim. As chamadas sao as do app.
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.Locale;

public class ConferirDatas {
    public static void main(String[] args) {
        Locale br = Locale.forLanguageTag("pt-BR");
        LocalDate segunda = LocalDate.of(2026, 1, 5);
        String dia = segunda.getDayOfWeek().getDisplayName(TextStyle.SHORT, br);
        String mes = segunda.format(DateTimeFormatter.ofPattern("MMMM 'de' yyyy", br));
        String dinheiro = NumberFormat.getCurrencyInstance(br).format(10);
        System.out.println(dia + " | " + mes + " | " + dinheiro);
        boolean certo = dia.startsWith("seg") && mes.equals("janeiro de 2026") && dinheiro.startsWith("R$") && dinheiro.endsWith("10,00");
        System.exit(certo ? 0 : 1);
    }
}
